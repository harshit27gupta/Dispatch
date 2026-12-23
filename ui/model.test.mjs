import assert from 'node:assert/strict';
import {seed,kill,pause,resume,restart,tick,acceptResult,sendLate,replay,replayActive,currentAttempt,workerJob,cancel,confirmCancel,createJob,createSchedule} from './dist/model.mjs';
const T=1_000_000;
let passed=0;
function test(name,fn){fn();passed++;console.log('PASS '+name);}
function fixture(){const s=seed(T);tick(s,T);return {s,j:s.jobs[0],w:s.workers[0]};}
function closeOthers(s,w){for(const x of s.workers)if(x!==w){x.status='expired';x.mode='kill';}}
test('kill holds running lease until expiry, then reassigns; killed worker cannot send',()=>{
 const {s,j,w}=fixture();assert(kill(s,w.id,T));tick(s,T+7999);assert.equal(j.state,'running');assert.equal(j.attempts.length,1);
 tick(s,T+8000);assert.equal(j.state,'running');assert.equal(j.crashes,1);assert.equal(j.failures,0);assert.notEqual(currentAttempt(j).worker,w.id);
 assert(!sendLate(s,j,1,T+8001));assert(!j.events.some(e=>e.title==='Late result rejected'));assert(restart(s,w.id,T+8002));assert.equal(w.incarnation,2);
});
test('pause: delayed response accepted before lease expiry, state succeeds',()=>{
 const {s,j,w}=fixture();assert(pause(s,w.id,T));assert(sendLate(s,j,1,T+7999));assert.equal(j.state,'succeeded');assert.equal(j.crashes,0);
 assert(!sendLate(s,j,1,T+8001));assert.equal(j.events.at(-1).title,'Late result rejected');
});
test('pause: expiry with no free worker rejects result while queued, then reassigns',()=>{
 const {s,j,w}=fixture();closeOthers(s,w);assert(pause(s,w.id,T));tick(s,T+8000);assert.equal(j.state,'queued');
 assert(!sendLate(s,j,1,T+8001));assert.equal(j.state,'queued');assert.equal(j.attempts.length,1);
 const spare=s.workers[5];assert(restart(s,spare.id,T+9000));assert.equal(j.state,'running');assert.notEqual(currentAttempt(j).worker,w.id);
 assert(!sendLate(s,j,1,T+9001));assert.equal(currentAttempt(j).token,2);
});
test('pause: stale result after reassignment and after success rejected',()=>{
 const {s,j,w}=fixture();pause(s,w.id,T);tick(s,T+8000);const a=currentAttempt(j);assert.equal(a.token,2);
 assert(!sendLate(s,j,1,T+8100));assert.equal(j.state,'running');
 assert(acceptResult(s,j,a.worker,a.token,'succeeded',T+8200));assert(!sendLate(s,j,1,T+8300));assert.equal(j.state,'succeeded');
 assert(resume(s,w.id,T+8400));assert.equal(w.incarnation,1);
});
test('resume before expiry renews same lease',()=>{
 const {s,j,w}=fixture();pause(s,w.id,T);assert(resume(s,w.id,T+4000));tick(s,T+9000);assert.equal(j.attempts.length,1);assert.equal(j.state,'running');
 assert(sendLate(s,j,1,T+9100));
});
test('cancelling holds slot; rejects success; matching acknowledgement releases',()=>{
 const {s,j,w}=fixture();pause(s,w.id,T);resume(s,w.id,T+1000);assert(cancel(s,j,T+1100));assert.equal(j.state,'cancelling');assert.equal(workerJob(s,w),j);
 assert(!sendLate(s,j,1,T+1200));assert.equal(j.state,'cancelling');assert(!confirmCancel(s,j,T+1300,w.id,99));assert(confirmCancel(s,j,T+1400,w.id,1));
 assert.equal(j.state,'cancelled');assert.notEqual(workerJob(s,w),j);assert(!sendLate(s,j,1,T+1500));
});
test('cancelling finishes at lease expiry even with unresponsive worker; no reassignment',()=>{
 const {s,j,w}=fixture();pause(s,w.id,T);cancel(s,j,T+1);tick(s,T+7999);assert.equal(j.state,'cancelling');assert.equal(workerJob(s,w),j);
 tick(s,T+8000);assert.equal(j.state,'cancelled');assert.equal(j.attempts.length,1);assert.equal(j.crashes,1);assert(!sendLate(s,j,1,T+8100));
});
test('priority, due time, numeric ID ordering across queued jobs',()=>{
 const s=seed(T);s.jobs=[];s.workers.forEach(w=>{w.status='expired';w.mode='kill';});
 const low=createJob(s,'low','default',0,1,3,2,T);
 const late=createJob(s,'late','default',1000,3,3,2,T);
 const earlier=createJob(s,'earlier','default',0,3,3,2,T);
 const tie=createJob(s,'tie','default',0,3,3,2,T);
 tick(s,T+1000);assert.equal(earlier.state,'queued');
 for(const [index,job] of [earlier,tie,late,low].entries()){restart(s,s.workers[index].id,T+2000+index);assert.equal(job.state,'running');assert.equal(currentAttempt(job).worker,s.workers[index].id);}
});
test('recurring schedule catches up once per planned timestamp',()=>{
 const s=seed(T);const sc=createSchedule(s,{name:'Recurring',queue:'default',interval:10000,runs:3,priority:2,maxFailures:3,maxCrashes:2},T);
 tick(s,T+35000);tick(s,T+35000);tick(s,T+100000);
 const jobs=s.jobs.filter(j=>j.scheduleId===sc.id);assert.equal(jobs.length,3);assert.deepEqual(jobs.map(j=>j.plannedAt),[T+10000,T+20000,T+30000]);assert.equal(sc.generated,3);
});
test('failure and crash budgets independently cap retrying',()=>{
 const {s,j,w}=fixture();j.maxFailures=1;j.maxCrashes=2;const a=currentAttempt(j);assert(acceptResult(s,j,a.worker,a.token,'failed',T+1000,'failure'));assert.equal(j.state,'dead');assert.equal(j.failures,1);assert.equal(j.crashes,0);
 const k=fixture();k.j.maxCrashes=1;kill(k.s,k.w.id,T);tick(k.s,T+8000);assert.equal(k.j.state,'dead');assert.equal(k.j.crashes,1);assert.equal(k.j.failures,0);
});
test('replay blocked while previous replay active; dead original immutable attempts',()=>{
 const {s}=fixture(),dead=s.jobs.find(j=>j.state==='dead'),history=JSON.stringify(dead.attempts);
 const copy=replay(s,dead,T+1000);assert(copy);assert(replayActive(s,dead));assert.equal(replay(s,dead,T+1001),null);
 const a=currentAttempt(copy);if(copy.state==='running')acceptResult(s,copy,a.worker,a.token,'succeeded',T+1002);else cancel(s,copy,T+1002);
 assert(replay(s,dead,T+1003));assert.equal(dead.state,'dead');assert.equal(JSON.stringify(dead.attempts),history);
});
console.log(passed+' simulation tests passed');
