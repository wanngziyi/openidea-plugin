import { spawn, execFileSync } from 'node:child_process';
import { readFile, lstat, writeFile } from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import WebSocket from 'ws';
import { connectSession, descriptorForPid } from './observe-session.mjs';

const root=path.resolve(import.meta.dirname,'..');
const java=execFileSync('/usr/libexec/java_home',['-v','17'],{encoding:'utf8'}).trim()+'/bin/java';
const cp=root+'/integration-tests/jdbc/target/classes:'+(await readFile(root+'/integration-tests/jdbc/target/classpath.txt','utf8')).trim();
const child=spawn(java,['-javaagent:'+root+'/agent/sql-agent.jar','-cp',cp,'io.openidea.sql.fixture.TransportProbe','postgresql'],{cwd:root,stdio:['pipe','pipe','pipe']});
let out='',err='',a,b;
child.stdout.on('data',d=>out+=d);child.stderr.on('data',d=>err+=d);
const exit=new Promise(resolve=>child.on('exit',code=>resolve(code)));
const wait=async predicate=>{
  const deadline=Date.now()+20000;
  while(!predicate()){
    if(child.exitCode!==null||Date.now()>deadline)throw new Error('Transport probe: '+err.slice(-2000));
    await new Promise(resolve=>setTimeout(resolve,25));
  }
};
const query=async(count,total)=>{
  child.stdin.write(`QUERY ${count} 1000\n`);
  await wait(()=>out.includes('TRANSPORT_DONE value='+total));
};
async function rejected(descriptor,{token=descriptor.authToken,protocol='openidea-sql-trace.v1',route='/sql-trace'}={}) {
  const socket=new WebSocket(`ws://127.0.0.1:${descriptor.port}${route}`,protocol,{headers:{Authorization:'Bearer '+token}});
  let opened=false;
  await new Promise((resolve,reject)=>{
    const timer=setTimeout(()=>{socket.terminate();reject(new Error('Rejected handshake timeout'));},5000);
    socket.on('open',()=>opened=true);
    socket.on('error',()=>{clearTimeout(timer);resolve();});
    socket.on('close',()=>{clearTimeout(timer);resolve();});
  });
  assert.equal(opened,false);
}
try{
  await wait(()=>out.includes('TRANSPORT_READY'));
  const d=await descriptorForPid(child.pid);
  const file=path.join(process.env.HOME,'.openidea-sql-trace/sessions',d.sessionId+'.json');
  assert.equal((await lstat(file)).mode&0o777,0o600);
  assert.equal((await lstat(path.dirname(file))).mode&0o777,0o700);
  await rejected(d,{token:'0'.repeat(64)});
  await rejected(d,{protocol:'wrong.protocol'});
  await rejected(d,{route:'/wrong-route'});
  a=await connectSession(child.pid);b=await connectSession(child.pid);
  await query(20,20);await a.drain();await b.drain();
  assert.equal(a.events.length,20);assert.equal(b.events.length,20);
  const last=a.events.at(-1).seq;
  a.close(); await query(15,35);await b.drain();
  a=await connectSession(child.pid,{afterSeq:last});await a.drain();
  assert.equal(a.events.length,15);
  assert.deepEqual(a.events.map(e=>e.parameters[0].value),Array.from({length:15},(_,i)=>String(i+21)));
  a.close();
  for(let i=0;i<10;i++){
    const temporary=await connectSession(child.pid);temporary.close();
    await query(5,40+i*5);
  }
  await b.drain();assert.equal(b.events.length,85);
  const before=b.events.at(-1).seq;
  await query(5000,5085);await b.drain();assert.equal(b.dropped,0);
  a=await connectSession(child.pid,{afterSeq:before});
  await wait(()=>a.dropped>0);
  assert.ok(a.events.length<5000);
  const report={passed:true,authentication:true,ownerOnlyFiles:true,replayed:15,reconnectCycles:10,overflowReported:a.dropped,fastClientLost:b.dropped,captured:b.events.length};
  console.log(JSON.stringify(report));
  await writeFile(root+'/target/transport-report.json',JSON.stringify(report,null,2));
  a.close();b.close();child.stdin.end('EXIT\n');assert.equal(await exit,0);
}finally{a?.close();b?.close();if(child.exitCode===null)child.kill('SIGTERM');}
