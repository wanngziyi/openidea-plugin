import { spawn } from 'node:child_process';
import { writeFile } from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import WebSocket from 'ws';
import { descriptorForPid } from './observe-session.mjs';

const root = path.resolve(import.meta.dirname, '..');
const child = spawn('java', ['-cp', [
  path.join(root, 'sql-agent/target/test-classes'),
  path.join(root, 'agent/sql-agent.jar')
].join(path.delimiter), 'io.openidea.sql.SessionHarness'], { cwd: root, stdio: ['ignore', 'pipe', 'pipe'] });
let stdout = '';
let socket;
child.stdout.on('data', data => stdout += data);
child.stderr.on('data', () => {});
const exited = new Promise(resolve => child.on('exit', resolve));

try {
  const deadline = Date.now() + 5000;
  while (!stdout.includes('SQL_TRACE_TEST_SESSION_READY')) {
    if (child.exitCode !== null || Date.now() > deadline) throw new Error('Wire fixture did not start');
    await new Promise(resolve => setTimeout(resolve, 25));
  }
  const descriptor = await descriptorForPid(child.pid);
  socket = new WebSocket(`ws://127.0.0.1:${descriptor.port}/sql-trace`, 'openidea-sql-trace.v1', {
    headers: { Authorization: `Bearer ${descriptor.authToken}` }
  });
  let subscribed = false;
  let frames = 0;
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('Binary wire handshake timeout')), 5000);
    socket.on('error', reject);
    socket.on('message', (bytes, isBinary) => {
      try {
        assert.equal(isBinary, true, 'OpenIDEA ignores text frames; server responses must be binary');
        const message = JSON.parse(bytes.toString());
        assert.equal(message.sessionId, descriptor.sessionId);
        assert.equal(message.protocolVersion, 1);
        frames++;
        if (message.type === 'hello') {
          socket.send(Buffer.from(JSON.stringify({ type: 'subscribe', protocolVersion: 1 })));
        }
        if (message.type === 'subscribed') subscribed = true;
        if (message.type === 'sql-execution') {
          assert.equal(subscribed, true);
          assert.equal(message.parameters[0].value, '7');
          clearTimeout(timer);
          resolve();
        }
      } catch (error) {
        clearTimeout(timer);
        reject(error);
      }
    });
  });
  async function rejectControl(payload, expectedCode) {
    const invalid = new WebSocket(`ws://127.0.0.1:${descriptor.port}/sql-trace`, 'openidea-sql-trace.v1', {
      headers: { Authorization: `Bearer ${descriptor.authToken}` }
    });
    try {
      const code = await new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error('Invalid binary control was not rejected')), 5000);
        invalid.on('open', () => invalid.send(payload));
        invalid.on('error', reject);
        invalid.on('close', code => { clearTimeout(timer); resolve(code); });
      });
      assert.equal(code, expectedCode);
    } finally {
      invalid.terminate();
    }
  }
  async function rejectLegacyHandshake(route, protocol) {
    const legacy = new WebSocket(`ws://127.0.0.1:${descriptor.port}${route}`, protocol, {
      headers: { Authorization: `Bearer ${descriptor.authToken}` }
    });
    try {
      await new Promise((resolve, reject) => {
        let rejected = false;
        const timer = setTimeout(() => reject(new Error('Legacy handshake was not rejected')), 5000);
        legacy.on('error', () => { rejected = true; });
        legacy.on('open', () => {
          clearTimeout(timer);
          reject(new Error('SQL Trace must not accept the legacy protocol or route'));
        });
        legacy.on('close', () => {
          clearTimeout(timer);
          if (rejected) resolve(); else reject(new Error('Legacy connection closed without handshake rejection'));
        });
      });
    } finally { legacy.terminate(); }
  }
  await rejectLegacyHandshake('/sql-log', 'openidea-sql-trace.v1');
  await rejectLegacyHandshake('/sql-trace', 'openidea-sql-log.v1');
  await rejectControl(Buffer.from([0xc3, 0x28]), 1008);
  await rejectControl(Buffer.alloc(4097, 0x20), 1009);
  await rejectControl(Buffer.from('{"type":"unknown"}'), 1008);
  const report = { passed: true, binaryRequests: true, binaryResponses: true, subscribed, frames,
    invalidUtf8Rejected: true, oversizedControlRejected: true, unknownControlRejected: true,
    legacyProtocolRejected: true, legacyRouteRejected: true,
    scope: 'Synthetic transport fixture only; not business SQL or native UI acceptance' };
  await writeFile(path.join(root, 'target/wire-report.json'), JSON.stringify(report, null, 2));
  console.log(JSON.stringify(report));
} finally {
  socket?.terminate();
  if (child.exitCode === null) child.kill('SIGTERM');
  await exited;
}
