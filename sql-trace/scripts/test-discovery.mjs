import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { execFileSync, spawn } from 'node:child_process';
import { mkdir, mkdtemp, readFile, readdir, realpath, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import WebSocket from 'ws';

const root = path.resolve(import.meta.dirname, '..');
const temporary = await mkdtemp(path.join(tmpdir(), 'sql-trace-discovery-'));
const home = path.join(temporary, 'home');
const project = path.join(temporary, 'project');
const classes = path.join(temporary, 'classes');
const registry = path.join(home, '.openidea-sql-trace', 'sessions');
const agent = path.resolve(process.env.SQL_TRACE_AGENT_JAR ?? path.join(root, 'agent/sql-agent.jar'));
const java = process.env.JAVA ?? 'java';
const javac = process.env.JAVAC ?? 'javac';
let child;
let socket;
let exited;
let stdout = '';
let stderr = '';

async function waitFor(predicate, label) {
  const deadline = Date.now() + 10000;
  while (!predicate()) {
    if (child?.exitCode !== null || Date.now() > deadline) throw new Error(`${label} failed`);
    await new Promise(resolve => setTimeout(resolve, 25));
  }
}

async function rejectHandshake(descriptor, route, protocol, token) {
  const invalid = new WebSocket(`ws://127.0.0.1:${descriptor.port}${route}`, protocol, {
    headers: { Authorization: `Bearer ${token}` }
  });
  try {
    await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Invalid handshake was not rejected')), 5000);
      let rejected = false;
      invalid.on('error', () => { rejected = true; });
      invalid.on('open', () => { clearTimeout(timer); reject(new Error('Invalid handshake accepted')); });
      invalid.on('close', () => {
        clearTimeout(timer);
        if (rejected) resolve(); else reject(new Error('Handshake closed without rejection'));
      });
    });
  } finally { invalid.terminate(); }
}

try {
  for (const directory of [home, project, classes]) await mkdir(directory);
  await assert.rejects(readdir(registry), { code: 'ENOENT' });
  // 只制造内存事件，不加载业务项目、JDBC 连接或数据库凭据。
  const source = path.join(temporary, 'DiscoveryProbe.java');
  await writeFile(source, `
import io.openidea.sql.bridge.Bridge;
import java.io.BufferedReader;
import java.io.InputStreamReader;

public final class DiscoveryProbe {
    public static void main(String[] args) throws Exception {
        if (Bridge.class.getClassLoader() != null) throw new AssertionError("bootstrap bridge missing");
        Object unconnected = new Object();
        Bridge.prepared(new Object(), unconnected, "SELECT ?", "org.postgresql.jdbc.PgConnection", false);
        Bridge.parameter(unconnected, "setString", new Object[]{1, "not captured before consent"});
        Object beforeSubscription = Bridge.begin(unconnected, "executeQuery", new Object[0]);
        Bridge.end(beforeSubscription, null, null);
        if (beforeSubscription != null)
            throw new AssertionError("capture enabled before subscription");
        System.out.println("UNCONNECTED_CAPTURE_DISABLED");
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        System.out.println("FIXTURE_READY");
        if (!"G".equals(input.readLine())) throw new AssertionError("fixture not released");
        Object statement = new Object();
        Bridge.prepared(new Object(), statement, "SELECT ? AS probe, ? AS note", "org.postgresql.jdbc.PgConnection", false);
        Bridge.parameter(statement, "setInt", new Object[]{1, 7});
        Bridge.parameter(statement, "setString", new Object[]{2, "SQL Trace discovery fixture"});
        Object execution = Bridge.begin(statement, "executeQuery", new Object[0]);
        Bridge.end(execution, null, null);
        System.out.println("FIXTURE_SQL_SENT");
        input.readLine();
    }
}
`);
  execFileSync(javac, ['--release', '8', '-cp', agent, '-d', classes, source], { stdio: 'pipe' });
  child = spawn(java, [`-Duser.home=${home}`, `-javaagent:${agent}`,
    '-cp', [classes, agent].join(path.delimiter), 'DiscoveryProbe'],
  { cwd: project, stdio: ['pipe', 'pipe', 'pipe'] });
  child.stdout.on('data', bytes => { stdout += bytes; });
  child.stderr.on('data', bytes => { stderr += bytes; });
  exited = new Promise((resolve, reject) => { child.once('exit', resolve); child.once('error', reject); });
  await waitFor(() => stdout.includes('FIXTURE_READY') && stderr.includes('SQL_TRACE_AGENT_READY protocol=1'), 'Agent premain');
  assert.ok(stdout.includes('UNCONNECTED_CAPTURE_DISABLED'));
  assert.ok(!stderr.includes('SQL_TRACE_AGENT_INIT_FAILED'));
  const files = (await readdir(registry)).filter(name => name.endsWith('.json'));
  assert.equal(files.length, 1);
  const descriptorFile = path.join(registry, files[0]);
  const descriptor = JSON.parse(await readFile(descriptorFile, 'utf8'));
  assert.equal(descriptor.protocolVersion, 1);
  assert.equal(descriptor.pid, String(child.pid));
  assert.equal(descriptor.workingDirectory, await realpath(project));
  assert.ok(descriptor.port > 0);
  assert.match(descriptor.authToken, /^[a-f0-9]{64}$/);
  if (process.platform !== 'win32') {
    assert.equal((await stat(path.dirname(registry))).mode & 0o777, 0o700);
    assert.equal((await stat(registry)).mode & 0o777, 0o700);
    assert.equal((await stat(descriptorFile)).mode & 0o777, 0o600);
  }
  await rejectHandshake(descriptor, '/sql-trace', 'openidea-sql-trace.v1', '0'.repeat(64));
  await rejectHandshake(descriptor, '/sql-log', 'openidea-sql-trace.v1', descriptor.authToken);
  await rejectHandshake(descriptor, '/sql-trace', 'openidea-sql-log.v1', descriptor.authToken);
  socket = new WebSocket(`ws://127.0.0.1:${descriptor.port}/sql-trace`, 'openidea-sql-trace.v1', {
    headers: { Authorization: `Bearer ${descriptor.authToken}` }
  });
  const events = [];
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('Agent SQL transport timeout')), 5000);
    socket.on('error', error => { clearTimeout(timer); reject(error); });
    socket.on('message', (bytes, binary) => {
      try {
        assert.equal(binary, true);
        const message = JSON.parse(bytes.toString());
        assert.equal(message.sessionId, descriptor.sessionId);
        assert.equal(message.protocolVersion, 1);
        events.push(message.type);
        if (message.type === 'hello') socket.send(Buffer.from(JSON.stringify({ type:'subscribe', protocolVersion:1 })));
        if (message.type === 'subscribed') child.stdin.write('G\n');
        if (message.type === 'sql-execution') {
          assert.ok(events.includes('subscribed'));
          assert.equal(message.sqlTemplate, 'SELECT ? AS probe, ? AS note');
          assert.equal(message.parameters[0].value, '7');
          assert.equal(message.parameters[1].value, 'SQL Trace discovery fixture');
          clearTimeout(timer);
          resolve();
        }
      } catch (error) { clearTimeout(timer); reject(error); }
    });
  });
  child.stdin.end('Q\n');
  assert.equal(await exited, 0);
  assert.equal((await readdir(registry)).filter(name => name.endsWith('.json')).length, 0);
  const report = {
    passed:true, initiallyMissingRegistry:true, actualPremain:true, descriptorPublished:true,
    captureDisabledBeforeSubscription:true,
    binaryHelloSubscribeAndSql:true, invalidTokenRejected:true,
    legacyRouteRejected:true, legacyProtocolRejected:true, cleanup:true,
    agentSha256:createHash('sha256').update(await readFile(agent)).digest('hex'),
    scope:'Temporary user.home; synthetic events only; no business JVM, database or native UI acceptance'
  };
  await mkdir(path.join(root, 'target'), { recursive:true });
  await writeFile(path.join(root, 'target/discovery-report.json'), JSON.stringify(report, null, 2) + '\n');
  console.log(JSON.stringify(report));
} finally {
  socket?.terminate();
  if (child && child.exitCode === null) child.kill('SIGTERM');
  if (exited) await exited;
  await rm(temporary, { recursive:true, force:true });
}
