import { spawn } from 'node:child_process';
import { readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { connectSession } from './observe-session.mjs';

const root = path.resolve(import.meta.dirname, '..');
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, 'bin/java') : 'java';
const frameworks = ['jdbc', 'jdbctemplate', 'hibernate', 'mybatis', 'mybatisplus', 'tkmybatis', 'mybatisflex'];
const note = "O'Brien 中文 ? FROM <script>probe</script>";
const results = [];

async function run(framework, database, agent) {
  const directory = path.join(root, 'integration-tests', framework);
  const dependencies = (await readFile(path.join(directory, 'target/classpath.txt'), 'utf8')).trim();
  const args = [...(agent ? [`-javaagent:${path.join(root, 'agent/sql-agent.jar')}`] : []),
    '-cp', path.join(directory, 'target/classes') + path.delimiter + dependencies,
    'io.openidea.sql.fixture.Main', database];
  const child = spawn(java, args, { cwd: root, stdio: ['pipe', 'pipe', 'pipe'] });
  let stdout = '', stderr = '', observer;
  const ended = new Promise(resolve => child.on('exit', (code, signal) => resolve({ code, signal })));
  child.stdout.on('data', data => stdout += data);
  child.stderr.on('data', data => stderr += data);
  const waitFor = async (predicate, description) => {
    const deadline = Date.now() + 30000;
    while (!predicate()) {
      if (child.exitCode !== null) throw new Error(`${description}: fixture exited (${child.exitCode}) ${stderr.slice(-2500)}`);
      if (Date.now() > deadline) throw new Error(`${description}: timeout ${stderr.slice(-2500)}`);
      await new Promise(resolve => setTimeout(resolve, 25));
    }
  };
  try {
    await waitFor(() => stdout.includes('FIXTURE_READY'), 'ready');
    if (agent) observer = await connectSession(child.pid);
    child.stdin.write('G');
    await waitFor(() => stdout.includes('FIXTURE_SUCCESS'), 'CRUD result');
    if (observer) {
      await observer.drain();
      await waitFor(() => observer.events.filter(e => e.sqlTemplate.toLowerCase().includes('sql_trace_probe')).length >= 6, 'JDBC events');
      const events = observer.events.filter(e => e.sqlTemplate.toLowerCase().includes('sql_trace_probe'));
      const parameters = events.flatMap(e => [...(e.parameters ?? []), ...(e.batch ?? []).flatMap(b => b.parameters ?? [])]);
      const boundNote = framework === 'mybatis' ? 'ENC:' + note : note;
      assert.ok(parameters.some(p => p.value === boundNote), `${framework}: missing actual string/TypeHandler binding`);
      assert.ok(parameters.some(p => p.value === '9007199254740993.12345'), `${framework}: decimal precision`);
      for (const verb of ['insert', 'select', 'update', 'delete'])
        assert.ok(events.some(e => e.sqlTemplate.trim().toLowerCase().startsWith(verb)), `${framework}: missing ${verb}`);
      assert.equal(observer.dropped, 0, `${framework}: unexpected dropped events`);
      assert.ok(events.every(e => e.database === database));
      assert.ok(events.every(e => e.source?.host === '127.0.0.1' && e.source?.databaseName === 'sql_trace_it'), 'Unexpected database source');
      if (framework === 'mybatisplus' || framework === 'mybatisflex')
        assert.ok(events.some(e => /\blimit\b/i.test(e.sqlTemplate)), 'pagination did not reach JDBC');
      if (framework === 'mybatis')
        assert.ok(events.some(e => /\bin\s*\(/i.test(e.sqlTemplate) && e.parameters.length >= 3), 'dynamic foreach/if not captured');
      if (framework === 'jdbc') {
        assert.ok(events.some(e => e.outcome === 'error'));
        const batch = observer.events.find(e => e.operation === 'batch' && e.batch?.length === 2 && e.outcome === 'success');
        assert.ok(batch, 'missing actual two-group batch');
        assert.deepEqual(batch.batch.map(b => b.parameters.find(p => p.index === 1)?.value), ['8','9']);
        assert.ok(observer.events.some(e => e.parameters?.some(p => p.kind === 'stream')), 'stream not classified');
      }
    }
    child.stdin.end();
    const exit = await ended;
    assert.equal(exit.code, 0, `${framework}/${database}: exit ${stderr.slice(-2000)}`);
    return { stdout: stdout.match(/FIXTURE_STREAM_BYTES=\d+/)?.[0] ?? 'FIXTURE_SUCCESS', events: observer?.events.length ?? 0 };
  } finally {
    observer?.close();
    if (child.exitCode === null && child.signalCode === null) child.kill('SIGTERM');
  }
}

for (const framework of frameworks) {
  for (const database of ['mysql', 'postgresql']) {
    try {
      const baseline = await run(framework, database, false);
      const observed = await run(framework, database, true);
      assert.equal(baseline.stdout, observed.stdout, 'Agent changed the observable fixture result or stream reads');
      const result = { framework, database, passed: true, capturedEvents: observed.events, resultEquivalent: true };
      results.push(result);
      console.log('PASS', framework, database, 'events=' + observed.events);
    } catch (error) {
      results.push({ framework, database, passed: false, error: error.message });
      console.error('FAIL', framework, database, error.message);
    }
    await writeFile(path.join(root, 'target/integration-report.json'), JSON.stringify(results, null, 2));
  }
}
if (results.some(r => !r.passed)) process.exitCode = 1;
