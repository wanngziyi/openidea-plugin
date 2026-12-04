import test from 'node:test';
import assert from 'node:assert/strict';
import { summarizeProfile } from '../scripts/profile-summary.mjs';

const benchmark = { measurementStartedAt: '2026-12-04T00:00:01Z', measurementEndedAt: '2026-12-04T00:00:10Z' };
const frame = name => ({ method: { type: { name }, name: 'run' } });
const execution = (classes, time = '2026-12-04T00:00:05Z') => ({
  type: 'jdk.ExecutionSample',
  values: { startTime: time, sampledThread: { javaName: 'main' },
    stackTrace: { frames: classes.map(frame) } }
});

test('fixture frames do not count as Agent overhead', () => {
  const summary = summarizeProfile({ recording: { events: [
    execution(['org/postgresql/jdbc/PgStatement', 'io/openidea/sql/fixture/Benchmark'])
  ] } }, benchmark);
  assert.equal(summary.mainExecutionSamples, 1);
  assert.equal(summary.mainAgentStackSamples, 0);
});

test('Agent samples are restricted to the measurement window', () => {
  const summary = summarizeProfile({ recording: { events: [
    execution(['io/openidea/sql/internal/bytebuddy/TypePool'], '2026-12-04T00:00:00Z'),
    execution(['io/openidea/sql/bridge/Bridge', 'io/openidea/sql/fixture/Benchmark']),
    { type: 'jdk.ObjectAllocationSample', values: {
      startTime: '2026-12-04T00:00:05Z', eventThread: { javaName: 'main' }, weight: 42,
      stackTrace: { frames: [frame('io/openidea/sql/bridge/Bridge')] }
    } }
  ] } }, benchmark);
  assert.equal(summary.mainExecutionSamples, 1);
  assert.equal(summary.mainAgentStackSamples, 1);
  assert.equal(summary.mainAgentSampledAllocationWeightBytes, 42);
});
