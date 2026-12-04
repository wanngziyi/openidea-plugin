import { readdir, readFile, lstat } from 'node:fs/promises';
import { homedir } from 'node:os';
import path from 'node:path';
import WebSocket from 'ws';

const registry = path.join(homedir(), '.openidea-sql-trace', 'sessions');

export async function descriptorForPid(pid) {
  for (const name of await readdir(registry)) {
    if (!/^[a-f0-9-]+\.json$/.test(name)) continue;
    const file = path.join(registry, name), stat = await lstat(file);
    if (!stat.isFile() || stat.isSymbolicLink() || stat.size > 8192) continue;
    const descriptor = JSON.parse(await readFile(file, 'utf8'));
    if (String(descriptor.pid) === String(pid)) return descriptor;
  }
  throw new Error('No live descriptor for the requested PID');
}

export async function connectSession(pid, { afterSeq = null } = {}) {
  const descriptor = await descriptorForPid(pid);
  const socket = new WebSocket(`ws://127.0.0.1:${descriptor.port}/sql-trace`, 'openidea-sql-trace.v1', {
    headers: { Authorization: `Bearer ${descriptor.authToken}` }
  });
  const events = [];
  let dropped = 0;
  let sources = [];
  let received = 0n;
  let watermark = null;
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => { socket.terminate(); reject(new Error('Agent subscription timeout')); }, 10000);
    socket.on('error', reject);
    socket.on('message', bytes => {
      let message;
      try { message = JSON.parse(bytes.toString()); } catch { reject(new Error('Invalid agent JSON')); return; }
      if (message.sessionId !== descriptor.sessionId || message.protocolVersion !== 1) { reject(new Error('Agent identity mismatch')); socket.close(); return; }
      if (message.type === 'hello') socket.send(Buffer.from(JSON.stringify({ type: 'subscribe', protocolVersion: 1, afterSeq })));
      if (message.type === 'hello' && message.lastSeq != null) received = BigInt(afterSeq ?? message.lastSeq);
      if (message.type === 'hello' || message.type === 'source-info') sources = message.sources ?? [];
      if (message.type === 'subscribed') {
        const start = BigInt(message.startSeq ?? 0);
        if (start > received) received = start;
        clearTimeout(timer); resolve();
      }
      if (message.type === 'sql-execution') { events.push(message); received = BigInt(message.seq) > received ? BigInt(message.seq) : received; }
      if (message.type === 'gap') dropped = message.droppedTotal;
      if (message.type === 'heartbeat' && message.lastSeq != null) watermark = BigInt(message.lastSeq);
    });
  });
  return {
    events, get dropped() { return dropped; }, get sources() { return sources; }, descriptor,
    async drain() {
      watermark = null;
      const deadline = Date.now() + 5000;
      while (Date.now() < deadline) {
        socket.send(Buffer.from(JSON.stringify({type:'ping'})));
        await new Promise(resolve => setTimeout(resolve, 25));
        if (watermark !== null && received >= watermark) return;
        if (dropped > 0) throw new Error('Agent reported a capture gap');
      }
      throw new Error('Agent flush watermark was not reached');
    },
    close: () => socket.close()
  };
}
