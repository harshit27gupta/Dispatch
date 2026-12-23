export const STATES = ['scheduled','queued','running','retrying','cancelling','succeeded','dead','cancelled'];
export const ACTIVE = ['scheduled','queued','running','retrying','cancelling'];
export const HEARTBEAT_TTL = 8000;
export const RETRY_DELAY = 3000;
const busy = j => ['running','cancelling'].includes(j.state);

export function record(j,at,title,detail,kind='info') { j.events.push({at,title,detail,kind}); }
export function currentAttempt(j) { return j.attempts.at(-1); }
export function workerJob(s,w) { return s.jobs.find(j=>busy(j)&&currentAttempt(j)?.worker===w.id&&currentAttempt(j)?.incarnation===w.incarnation); }
function newJob(s,options,now) {
  const plannedAt=options.plannedAt??now;
  const j={id:'job-'+s.sequence++,name:options.name,queue:options.queue??'default',state:plannedAt>now?'scheduled':'queued',
    created:now,plannedAt,due:plannedAt,priority:options.priority??2,maxFailures:options.maxFailures??3,maxCrashes:options.maxCrashes??2,
    failures:0,crashes:0,attempts:[],events:[],payload:{task:options.name},replayOf:options.replayOf??null,
    replayRoot:options.replayRoot??null,scheduleId:options.scheduleId??null};
  s.jobs.push(j);record(j,now,'Created',options.scheduleId?'Recurring occurrence · '+options.scheduleId:'Synthetic job created');
  return j;
}
export function seed(now=Date.now()) {
  const s={jobs:[],workers:[],sequence:101,scheduleSeq:1,schedules:[],now};
  s.workers=[1,2,3,4,5,6].map(i=>({id:'worker-0'+i,zone:i<4?'region-a':'region-b',status:'online',mode:null,incarnation:1,lastHeartbeat:now,expires:null}));
  const rows=[
    ['Generate invoice PDF','running','billing','worker-01',3,3,2],
    ['Send welcome email','succeeded','notifications','worker-02',2,3,2],
    ['Rebuild search index','scheduled','maintenance',null,1,3,2],
    ['Sync inventory','queued','default',null,3,3,2],
    ['Export monthly report','dead','billing','worker-03',2,3,2],
    ['Purge stale sessions','cancelled','maintenance',null,1,2,2],
    ['Deliver webhook','retrying','notifications','worker-02',2,3,2],
    ['Resize product images','running','media','worker-03',2,3,2],
  ];
  rows.forEach(([name,state,queue,worker,priority,maxFailures,maxCrashes],i)=>{
    const created=now-(i+2)*60000;
    const j=newJob(s,{name,queue,priority,maxFailures,maxCrashes,plannedAt:state==='scheduled'?now+120000:created},created);
    j.state=state;j.due=state==='scheduled'?now+120000:state==='retrying'?now+180000:created;
    j.payload={task:name.toLowerCase().replaceAll(' ','_'),reference:'demo-'+j.id};
    if(worker) {
      const n=state==='dead'?3:1;
      for(let k=1;k<=n;k++){
        const start=created+k*7000,result=state==='running'?'running':state==='succeeded'?'succeeded':'failed';
        j.attempts.push({number:k,token:k,worker,incarnation:1,start,end:result==='running'?null:start+2000,result,
          error:result==='failed'?(state==='dead'?'UPSTREAM_503: dependency unavailable':'HTTP_429: rate limited'):null,canReport:false});
        if(result==='failed')j.failures++;
      }
    }
  });
  return s;
}
export function availableWorker(s) {
  return s.workers.find(w=>w.status==='online'&&!workerJob(s,w));
}
function assign(s,j,w,now) {
  const n=j.attempts.length+1;
  j.attempts.push({number:n,token:n,worker:w.id,incarnation:w.incarnation,start:now,end:null,result:'running',error:null,canReport:false});
  j.state='running';record(j,now,'Attempt '+n+' assigned',w.id+' · lease '+n+' · priority P'+j.priority);
}
export function dispatch(s,now) {
  const waiting=s.jobs.filter(j=>j.state==='queued'&&j.due<=now)
    .sort((a,b)=>b.priority-a.priority||a.due-b.due||Number(a.id.split('-').at(-1))-Number(b.id.split('-').at(-1)));
  for(const j of waiting){const w=availableWorker(s);if(!w)break;assign(s,j,w,now);}
}
function stopWorker(s,id,now,mode) {
  const w=s.workers.find(x=>x.id===id);
  if(!w||w.status!=='online')return false;
  w.status=mode==='pause'?'paused':'killed';w.mode=mode;w.lastHeartbeat=now;w.expires=now+HEARTBEAT_TTL;
  const j=workerJob(s,w);
  if(j){const a=currentAttempt(j);a.canReport=mode==='pause';
    record(j,now,mode==='pause'?'Worker paused':'Worker killed',id+' stopped heartbeats. Lease '+a.token+' remains held until expiry.'+(mode==='kill'?' This incarnation will never send a result.':' It may later report.'),'warn');}
  if(mode==='kill')for(const j of s.jobs)for(const a of j.attempts)if(a.worker===id&&a.incarnation===w.incarnation)a.canReport=false;
  return true;
}
export const kill=(s,id,now)=>stopWorker(s,id,now,'kill');
export const pause=(s,id,now)=>stopWorker(s,id,now,'pause');
export function resume(s,id,now) {
  tick(s,now);
  const w=s.workers.find(x=>x.id===id);
  if(!w||w.mode!=='pause'||!['paused','expired'].includes(w.status))return false;
  w.status='online';w.expires=null;w.lastHeartbeat=now;w.mode=null;
  const j=workerJob(s,w);if(j)record(j,now,'Worker resumed',id+' renewed its existing lease');
  dispatch(s,now);return true;
}
export function restart(s,id,now) {
  tick(s,now);
  const w=s.workers.find(x=>x.id===id);
  if(!w||w.status!=='expired'||w.mode!=='kill')return false;
  w.status='online';w.incarnation++;w.mode=null;w.expires=null;w.lastHeartbeat=now;dispatch(s,now);return true;
}
function retryOrDead(j,now,kind) {
  const exhausted=j.failures>=j.maxFailures||j.crashes>=j.maxCrashes;
  j.state=exhausted?'dead':kind==='crash'?'queued':'retrying';
  j.due=exhausted?now:kind==='crash'?now:now+RETRY_DELAY;
  record(j,now,exhausted?'Retry budget exhausted':kind==='crash'?'Job requeued':'Retry scheduled',
    'Failures '+j.failures+'/'+j.maxFailures+' · crashes '+j.crashes+'/'+j.maxCrashes,exhausted?'warn':'info');
}
function expire(s,w,now) {
  const j=workerJob(s,w);const at=w.expires??now;
  w.status='expired';
  if(!j)return;
  const a=currentAttempt(j);a.end=at;a.result='expired';a.error='HEARTBEAT_EXPIRED: worker lease lost';j.crashes++;
  record(j,at,'Heartbeat expired',w.id+' · lease '+a.token+' invalidated; crash counted','warn');
  if(j.state==='cancelling'){j.state='cancelled';record(j,at,'Cancellation finalized','Lease expired; worker slot released','warn');}
  else retryOrDead(j,at,'crash');
}
function expireDue(s,now) {
  for(const w of s.workers)if(['paused','killed'].includes(w.status)&&now>=w.expires)expire(s,w,now);
}
export function acceptResult(s,j,workerId,token,result,now,error=null,incarnation=null) {
  // Process expiry first even if the periodic tick has not run yet.
  expireDue(s,now);
  const a=currentAttempt(j),w=s.workers.find(w=>w.id===workerId);
  const matches=j.state==='running'&&a?.result==='running'&&a.token===token&&a.worker===workerId&&
    (incarnation===null||incarnation===a.incarnation)&&w?.incarnation===a.incarnation&&
    (w.status==='online'||w.status==='paused')&&(w.expires===null||now<w.expires);
  if(!matches){
    record(j,now,'Late result rejected',workerId+' · lease '+token+' not valid for state '+j.state+'. Job state unchanged by result.','reject');
    dispatch(s,now);return false;
  }
  a.result=result;a.error=error;a.end=now;
  if(result==='succeeded'){j.state='succeeded';record(j,now,'Result accepted',workerId+' · lease '+token,'success');}
  else {j.failures++;retryOrDead(j,now,'failure');}
  dispatch(s,now);return true;
}
export function sendLate(s,j,token,now) {
  const a=j.attempts.find(a=>a.token===token);
  if(!a?.canReport)return false;
  // Explicit test packet from a paused attempt, whether or not the worker resumed.
  return acceptResult(s,j,a.worker,a.token,'succeeded',now,null,a.incarnation);
}
export function cancel(s,j,now) {
  expireDue(s,now);
  if(!ACTIVE.includes(j.state)||j.state==='cancelling')return false;
  if(j.state==='running'){j.state='cancelling';record(j,now,'Cancellation requested','Worker stays busy until matching cancellation acknowledgement or lease expiry','warn');}
  else {j.state='cancelled';record(j,now,'Cancelled','No active lease','warn');}
  return true;
}
export function confirmCancel(s,j,now,workerId,token) {
  expireDue(s,now);const a=currentAttempt(j),w=s.workers.find(w=>w.id===a?.worker);
  if(j.state!=='cancelling'||a.worker!==workerId||a.token!==token||w?.status!=='online'||w.incarnation!==a.incarnation)return false;
  a.result='cancelled';a.end=now;a.error='Cancelled by operator';
  j.state='cancelled';record(j,now,'Cancellation confirmed',w.id+' acknowledged lease '+a.token+'; worker slot released','warn');
  dispatch(s,now);return true;
}
export function replayActive(s,j) {
  const root=j.replayRoot??j.id;
  return s.jobs.find(x=>x.replayRoot===root&&ACTIVE.includes(x.state));
}
export function replay(s,j,now) {
  if(j.state!=='dead'||replayActive(s,j))return null;
  const copy=newJob(s,{name:j.name,queue:j.queue,priority:j.priority,maxFailures:j.maxFailures,maxCrashes:j.maxCrashes,replayOf:j.id,replayRoot:j.replayRoot??j.id},now);
  copy.payload={...j.payload};record(copy,now,'Replayed from '+j.id,'Fresh job and budgets; original attempts preserved');record(j,now,'Replay created',copy.id);tick(s,now);return copy;
}
export function createJob(s,name,queue,delay,priority,maxFailures,maxCrashes,now) {
  const j=newJob(s,{name,queue,plannedAt:now+delay,priority,maxFailures,maxCrashes},now);tick(s,now);return j;
}
export function createSchedule(s,{name,queue,interval,runs,priority,maxFailures,maxCrashes},now) {
  const sc={id:'schedule-'+s.scheduleSeq++,name,queue,interval,runs,priority,maxFailures,maxCrashes,first:now+interval,next:now+interval,generated:0};
  s.schedules.push(sc);return sc;
}
export function tick(s,now) {
  s.now=now;expireDue(s,now);
  for(const w of s.workers)if(w.status==='online')w.lastHeartbeat=now;
  // Each planned timestamp has a unique identity; finite demo schedule catches up without duplicates.
  for(const sc of s.schedules){
    while(sc.generated<sc.runs&&sc.next<=now){
      const plannedAt=sc.next;
      if(!s.jobs.some(j=>j.scheduleId===sc.id&&j.plannedAt===plannedAt))
        newJob(s,{...sc,scheduleId:sc.id,plannedAt},now);
      sc.generated++;sc.next=sc.first+sc.generated*sc.interval;
    }
  }
  for(const j of s.jobs)if(['scheduled','retrying'].includes(j.state)&&now>=j.due){
    j.state='queued';record(j,now,'Due time reached','Job queued for automatic dispatch');
  }
  dispatch(s,now);
}
