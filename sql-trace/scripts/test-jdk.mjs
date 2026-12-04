import { spawn, execFileSync } from 'node:child_process';
import { readFile, writeFile } from 'node:fs/promises';
import path from 'node:path';
import assert from 'node:assert/strict';
import { connectSession } from './observe-session.mjs';

const root = path.resolve(import.meta.dirname, '..');
const jdk8 = path.join(root, 'target/tools/jdk8');
const paths = [
  ['8', path.join(jdk8, 'Contents/Home/bin/java')],
  ...['17','21'].map(version => [version, execFileSync('/usr/libexec/java_home', ['-v',version], {encoding:'utf8'}).trim() + '/bin/java'])
];
const cp = root + '/sql-agent/target/test-classes:' + (await readFile(root+'/integration-tests/common/target/classpath.txt','utf8')).trim();
const results = [];
for (const [version, java] of paths) {
  for (const database of ['mysql','postgresql']) {
    const child = spawn(java, ['-javaagent:'+root+'/agent/sql-agent.jar','-cp',cp,'io.openidea.sql.JdkSmoke',database], {cwd:root,stdio:['pipe','pipe','pipe']});
    let out='', err='', observer;
    child.stdout.on('data',data=>out+=data); child.stderr.on('data',data=>err+=data);
    const ended=new Promise(resolve=>child.on('exit',code=>resolve(code)));
    const wait=async predicate=>{
      const deadline=Date.now()+15000;
      while(!predicate()){
        if(child.exitCode!==null||Date.now()>deadline)throw new Error('JDK fixture failed: '+err.slice(-1500));
        await new Promise(resolve=>setTimeout(resolve,25));
      }
    };
    try {
      await wait(()=>out.includes('FIXTURE_READY'));
      observer=await connectSession(child.pid); child.stdin.write('G');
      await wait(()=>out.includes('FIXTURE_SUCCESS')); await observer.drain();
      const event=observer.events.find(e=>e.sqlTemplate.includes('jdk_smoke'));
      assert.ok(event); assert.equal(event.parameters[0].value,"JDK 中文 O'Brien"); assert.equal(observer.dropped,0);
      child.stdin.end(); assert.equal(await ended,0);
      results.push({jdk:version,database,passed:true});console.log('PASS JDK'+version,database);
    } finally {observer?.close();if(child.exitCode===null)child.kill('SIGTERM');}
  }
}
await writeFile(root+'/target/jdk-report.json',JSON.stringify(results,null,2));
