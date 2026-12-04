export function summarizeProfile(recording, benchmark) {
  const start = Date.parse(benchmark.measurementStartedAt);
  const end = Date.parse(benchmark.measurementEndedAt);
  const events = recording.recording.events.filter(event => {
    const time = Date.parse(event.values.startTime);
    return time >= start && time <= end;
  });
  const samples = events.filter(event => event.type === 'jdk.ExecutionSample');
  const mainSamples = samples.filter(event => event.values.sampledThread?.javaName === 'main');
  const frames = event => event.values.stackTrace?.frames ?? [];
  const agentStack = event => frames(event).some(frame => {
    const name = frame.method.type.name;
    return name.startsWith('io/openidea/sql/bridge/')
      || name.startsWith('io/openidea/sql/internal/')
      || name === 'io/openidea/sql/Agent' || name.startsWith('io/openidea/sql/Agent$')
      || name === 'io/openidea/sql/SessionServer' || name.startsWith('io/openidea/sql/SessionServer$');
  });
  const topFrames = {};
  for (const event of mainSamples) {
    const frame = frames(event)[0];
    if (!frame) continue;
    const name = frame.method.type.name + '.' + frame.method.name;
    topFrames[name] = (topFrames[name] ?? 0) + 1;
  }
  const allocations = events.filter(event => event.type === 'jdk.ObjectAllocationSample');
  const mainAllocations = allocations.filter(event => event.values.eventThread?.javaName === 'main');
  const cpu = events.filter(event => event.type === 'jdk.CPULoad');
  const heap = events.filter(event => event.type === 'jdk.GCHeapSummary');
  return {
    executionSamples: samples.length, mainExecutionSamples: mainSamples.length,
    mainAgentStackSamples: mainSamples.filter(agentStack).length, mainTopFrames: topFrames,
    allocationSamples: allocations.length,
    mainSampledAllocationWeightBytes: mainAllocations.reduce((sum, event) => sum + event.values.weight, 0),
    mainAgentSampledAllocationWeightBytes: mainAllocations.filter(agentStack)
      .reduce((sum, event) => sum + event.values.weight, 0),
    jvmCpuLoadMean: cpu.length ? cpu.reduce((sum, event) =>
      sum + event.values.jvmUser + event.values.jvmSystem, 0) / cpu.length : null,
    heapUsedSamplesBytes: heap.map(event => event.values.heapUsed),
    scope: 'One profiled run per mode; only direct Agent class frames counted; allocation weights are estimates and GC samples are not a peak/retained-memory proof'
  };
}
