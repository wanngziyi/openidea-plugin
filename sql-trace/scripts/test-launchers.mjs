import { spawn, execFileSync } from 'node:child_process';
import { readFile, writeFile, mkdir, access } from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { connectSession } from './observe-session.mjs';

const root = path.resolve(import.meta.dirname, '..');
const java = execFileSync('/usr/libexec/java_home', ['-v','17'], {encoding:'utf8'}).trim()+'/bin/java';
const agent = root+'/agent/sql-agent.jar';
const results = [];

async function commandProbe(name, command, args, fileHandshake = null) {
  const child = spawn(command, args, {cwd:root,stdio:['pipe','pipe','pipe']});
  let out='',err='',observer;
  child.stdout.on('data',data=>out+=data);child.stderr.on('data',data=>err+=data);
  const ended=new Promise(resolve=>child.on('exit',code=>resolve(code)));
  const wait=async predicate=>{
    const deadline=Date.now()+60000;
    while(!await predicate()){
      if(child.exitCode!==null||Date.now()>deadline)throw new Error(name+': '+err.slice(-2000)+' '+out.slice(-2000));
      await new Promise(resolve=>setTimeout(resolve,25));
    }
  };
  const exists=async file=>{try{await access(file);return true;}catch{return false;}};
  try {
    let pid;
    if(fileHandshake){
      await wait(()=>exists(fileHandshake+'/ready'));
      pid=Number(await readFile(fileHandshake+'/ready','utf8'));
    }else{
      await wait(()=>/FIXTURE_READY pid=\d+/.test(out));
      pid=Number(out.match(/FIXTURE_READY pid=(\d+)/)[1]);
    }
    observer=await connectSession(pid);
    if(fileHandshake)await writeFile(fileHandshake+'/go','go');else child.stdin.write('G');
    if(fileHandshake)await wait(()=>exists(fileHandshake+'/done'));else await wait(()=>out.includes('FIXTURE_SUCCESS'));
    await observer.drain();
    assert.ok(observer.events.length>0);
    assert.equal(observer.dropped,0);
    if(fileHandshake){
      assert.ok(observer.events.some(e=>e.sqlTemplate.includes('maven_fork_probe')));
      await writeFile(fileHandshake+'/release','release');
    }else child.stdin.end();
    assert.equal(await ended,0,err.slice(-2000));
    assert.ok(!out.includes('Corrupted channel'), 'Agent corrupted Surefire stdout protocol');
    results.push({name,passed:true,pid,captured:observer.events.length});
    console.log('PASS',name,'pid='+pid,'events='+observer.events.length);
  }finally{observer?.close();if(child.exitCode===null)child.kill('SIGTERM');}
}

await commandProbe('Spring Boot executable nested JAR',java,
  ['-Dfixture.expectBootLoader=true','-javaagent:'+agent,'-jar',root+'/integration-tests/boot/target/boot-0.1.0.jar','mysql']);
await commandProbe('Maven spring-boot:run','mvn',
  ['-B','-ntp','-q','-f',root+'/integration-tests/boot/pom.xml','spring-boot:run',
   '-Dspring-boot.run.agents='+agent,'-Dspring-boot.run.arguments=postgresql']);
for(const [name,goal,database] of [['Surefire + JaCoCo','test','mysql'],['Failsafe + JaCoCo','verify','postgresql']]){
  const marker=root+'/target/maven-probe/'+name.split(' ')[0]+'-'+Date.now();
  await mkdir(marker,{recursive:true});
  const args=['-B','-ntp','-q','-f',root+'/integration-tests/maven-test/pom.xml',goal,
    '-DsqlTraceAgent=-javaagent:'+agent,'-Dfixture.marker='+marker,'-Dfixture.database='+database];
  if(goal==='verify')args.push('-Pfailsafe');
  await commandProbe(name,'mvn',args,marker);
}
await writeFile(root+'/target/launcher-report.json',JSON.stringify(results,null,2));
