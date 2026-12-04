import { spawn, execFileSync } from 'node:child_process';
import { readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { connectSession } from './observe-session.mjs';

const root=path.resolve(import.meta.dirname,'..');
const java=execFileSync('/usr/libexec/java_home',['-v','17'],{encoding:'utf8'}).trim()+'/bin/java';
const cp=root+'/integration-tests/jdbc/target/classes:'+(await readFile(root+'/integration-tests/jdbc/target/classpath.txt','utf8')).trim();
async function run(database,rate,agent){
  const count=1000;
  const child=spawn(java,[...(agent?['-javaagent:'+root+'/agent/sql-agent.jar']:[]),'-cp',cp,'io.openidea.sql.fixture.Main',database,'benchmark',String(rate),String(count)],{cwd:root,stdio:['pipe','pipe','pipe']});
  let out='',err='',observer;
  child.stdout.on('data',d=>out+=d);child.stderr.on('data',d=>err+=d);
  const exit=new Promise(resolve=>child.on('exit',code=>resolve(code)));
  const wait=async predicate=>{
    const deadline=Date.now()+40000;
    while(!predicate()){
      if(child.exitCode!==null||Date.now()>deadline)throw new Error('Benchmark failed '+err.slice(-1000));
      await new Promise(resolve=>setTimeout(resolve,25));
    }
  };
  try{
    await wait(()=>out.includes('FIXTURE_READY'));
    if(agent)observer=await connectSession(child.pid);
    child.stdin.write('G');await wait(()=>out.includes('FIXTURE_SUCCESS'));
    if(observer){await observer.drain();assert.equal(observer.events.filter(e=>e.sqlTemplate.includes('benchmark')).length,count+200);assert.equal(observer.dropped,0);}
    const result=JSON.parse(out.match(/BENCHMARK_RESULT=(\{.*\})/)[1]);
    child.stdin.end();assert.equal(await exit,0);
    return result;
  }finally{observer?.close();if(child.exitCode===null)child.kill('SIGTERM');}
}
const results=[];
for(const database of ['mysql','postgresql'])for(const rate of [100,1000]){
  const rounds=[];
  for(let i=0;i<3;i++)rounds.push({baseline:await run(database,rate,false),agent:await run(database,rate,true)});
  const median=values=>values.sort((a,b)=>a-b)[1];
  const baseline=median(rounds.map(r=>r.baseline.p95Nanos)),observed=median(rounds.map(r=>r.agent.p95Nanos));
  const result={database,rate,p95BaselineNanos:baseline,p95AgentNanos:observed,p95Increase:(observed/baseline-1),withinInitial10PercentTarget:observed/baseline<=1.1,rounds};
  results.push(result);console.log(database,rate,JSON.stringify({baseline,observed,increase:result.p95Increase}));
  await writeFile(root+'/target/performance-report.json',JSON.stringify(results,null,2));
}
