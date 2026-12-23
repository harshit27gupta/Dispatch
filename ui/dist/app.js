import { STATES, ACTIVE, HEARTBEAT_TTL, seed, tick, kill, pause, resume, restart, currentAttempt,
  workerJob, acceptResult, sendLate, replay, replayActive, cancel, confirmCancel, createJob, createSchedule } from './model.mjs';

const el=id=>document.getElementById(id);
const esc=s=>String(s??'—').replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const time=t=>t==null?'—':new Date(t).toLocaleTimeString('en-GB',{hour12:false});
const date=t=>t==null?'—':new Date(t).toLocaleDateString('en-GB',{day:'numeric',month:'short'})+' · '+time(t);
const badge=s=>'<span class="badge '+esc(s)+'">'+esc(s)+'</span>';
const btn=(text,action,id='',style='',disabled=false)=>'<button class="'+style+'" data-action="'+action+'" data-id="'+esc(id)+'" '+(disabled?'disabled':'')+'>'+text+'</button>';
const link=j=>'<a class="link" href="#job/'+esc(j.id)+'">'+esc(j.name)+'</a><div class="secondary mono">'+esc(j.id)+'</div>';
const count=s=>data.jobs.filter(j=>j.state===s).length;
const getJob=id=>data.jobs.find(j=>j.id===id);
const workerFor=j=>data.workers.find(w=>w.id===currentAttempt(j)?.worker);
const isBusy=j=>['running','cancelling'].includes(j.state);
const budget=j=>'<span title="Execution failures; heartbeat-expiry crashes">F '+j.failures+'/'+j.maxFailures+' · C '+j.crashes+'/'+j.maxCrashes+'</span>';
const priority=j=>'<span class="priority p'+j.priority+'">P'+j.priority+'</span>';
let data=seed(),filter='all',search='',queueFilter='all',toastTimer;
const storageKey='dispatch-simulation-v2';
try{const saved=JSON.parse(localStorage.getItem(storageKey));if(saved?.jobs&&saved?.workers&&saved?.schedules)data=saved;}catch{}
function save(){try{localStorage.setItem(storageKey,JSON.stringify(data));}catch{}}
function notify(text){el('toast').textContent=text;el('toast').style.display='block';clearTimeout(toastTimer);toastTimer=setTimeout(()=>el('toast').style.display='none',3500);}
const head=(title,subtitle,actions='')=>'<div class="page-head"><div><h1>'+title+'</h1><p class="sub">'+subtitle+'</p></div><div class="actions">'+actions+'</div></div>';
const panel=(title,body,right='')=>'<section class="panel"><div class="panel-head"><h2>'+title+'</h2>'+right+'</div>'+body+'</section>';
const table=(cols,rows)=>'<div class="table-wrap"><table><thead><tr>'+cols.map(x=>'<th>'+x+'</th>').join('')+'</tr></thead><tbody>'+rows.join('')+'</tbody></table></div>';
const empty=msg=>'<div class="empty">'+msg+'</div>';
const row=xs=>'<tr>'+xs.map(x=>'<td>'+x+'</td>').join('')+'</tr>';
const kv=(label,value)=>'<div><dt>'+label+'</dt><dd>'+value+'</dd></div>';
const atLeastOnce='<div class="notice"><strong>Execution guarantee:</strong> jobs may run more than once. Lease fencing rejects stale results; it cannot undo duplicate side effects.</div>';
function jobRows(jobs,compact=false){return jobs.map(j=>row([link(j),badge(j.state),priority(j),esc(j.queue),
  ...(compact?[]:[isBusy(j)?esc(currentAttempt(j)?.worker):'—',date(j.due)]),budget(j)]));}
function schedulePanel(){
  return panel('Recurring schedules',data.schedules.length?table(['Schedule','Queue','Priority','Interval','Generated','Next planned time'],data.schedules.map(s=>row([
    '<strong>'+esc(s.name)+'</strong><div class="secondary mono">'+s.id+'</div>',esc(s.queue),priority(s),s.interval/1000+'s',
    s.generated+' / '+s.runs,s.generated===s.runs?'Finished':date(s.next)
  ]))):empty('No recurring schedules yet. Create one to generate unique planned-time occurrences.'),btn('New schedule','schedule','','small primary'))+
  '<p class="sub">Each schedule generates one job per planned timestamp. Missed demo occurrences are caught up on the next tick. Demo schedules end after the configured number of runs.</p>';
}
function overview(){
  const j=getJob('job-101'),w=j?.state==='running'?workerFor(j):null;
  return head('Overview','Observe automatic dispatch, worker leases and recovery in a simulated scheduler.',btn('New job','new','','primary'))+
  '<section class="callout"><div><div class="eyebrow">INTERACTIVE FAILURE DEMO</div><h2>Lease fencing under worker failure</h2><p><strong>Pause</strong> lets a worker report an old result; <strong>kill</strong> means that incarnation never reports. The scheduler waits 8 seconds before reclaiming its lease. Try the late-result button on a paused attempt at any stage.</p></div><div class="actions"><a class="button-link" href="#job/job-101">Open failure demo</a>'+(w?.status==='online'?btn('Pause worker','pause',w.id)+btn('Kill worker','kill',w.id,'danger'):'')+'</div></section>'+
  '<div class="stats">'+[['Total jobs',data.jobs.length,'All synthetic jobs','all'],['Running',count('running'),'Assigned, excluding cancelling','running'],['Waiting',count('scheduled')+count('queued')+count('retrying'),'Scheduled, queued or retrying','waiting'],['Dead-lettered',count('dead'),'Exhausted one retry budget','dead']].map(([name,n,desc,f])=>'<a class="stat" href="#'+(f==='dead'?'dead':'jobs')+'" data-filter="'+f+'"><label>'+name+'</label><strong>'+n+'</strong><small>'+desc+'</small></a>').join('')+'</div>'+
  '<div class="grid">'+panel('Recent jobs',table(['Job','State','Priority','Queue','Budgets'],jobRows([...data.jobs].reverse().slice(0,6),true)),'<a href="#jobs" class="link">View all jobs</a>')+
  panel('State distribution','<div class="panel-body">'+STATES.map(s=>'<div class="bar-row"><span class="muted">'+s+'</span><div class="track"><div class="fill" style="width:'+100*count(s)/Math.max(1,data.jobs.length)+'%"></div></div><strong>'+count(s)+'</strong></div>').join('')+'</div>')+'</div>'+
  panel('Worker pool',table(['Worker','Zone','Status','Assigned job'],data.workers.map(w=>row(['<a class="link mono" href="#workers">'+w.id+'</a>',esc(w.zone),badge(w.status),workerJob(data,w)?link(workerJob(data,w)):'Idle']))),'<a href="#workers" class="link">Manage workers</a>')+schedulePanel()+atLeastOnce;
}
function jobsView(){
  const jobs=[...data.jobs].sort((a,b)=>b.created-a.created||Number(b.id.slice(4))-Number(a.id.slice(4))).filter(j=>(filter==='all'||(filter==='waiting'?['scheduled','queued','retrying'].includes(j.state):filter===j.state))&&(queueFilter==='all'||j.queue===queueFilter)&&[j.name,j.id,j.queue].join(' ').toLowerCase().includes(search.toLowerCase()));
  return head('Jobs','Automatic dispatch: higher priority, earliest due time, then ascending job ID. F = failures; C = crashes.',btn('New schedule','schedule')+btn('New job','new','','primary'))+
  '<section class="panel"><div class="filterbar"><input id="search" type="search" placeholder="Search job name or ID" aria-label="Search jobs" value="'+esc(search)+'"><select id="filter" aria-label="Filter state">'+['all','waiting',...STATES].map(s=>'<option value="'+s+'" '+(s===filter?'selected':'')+'>'+(s==='all'?'All states':s==='waiting'?'All waiting':s)+'</option>').join('')+'</select><select id="queue-filter" aria-label="Filter queue">'+['all',...new Set(data.jobs.map(j=>j.queue))].map(q=>'<option value="'+esc(q)+'" '+(q===queueFilter?'selected':'')+'>'+(q==='all'?'All queues':esc(q))+'</option>').join('')+'</select></div>'+
  (jobs.length?table(['Job','State','Priority','Queue','Worker','Due time','Budgets'],jobRows(jobs)):empty('No jobs match your filters.'))+
  '<div class="notice">'+jobs.length+' of '+data.jobs.length+' simulated jobs. Select a job to inspect its attempts.</div>'+atLeastOnce+'</section>'+schedulePanel();
}
function workerActions(w){
  if(w.status==='online')return btn('Pause worker','pause',w.id,'small')+btn('Kill worker','kill',w.id,'small danger');
  if(w.status==='paused'||(w.status==='expired'&&w.mode==='pause'))return btn('Resume worker','resume',w.id,'small primary');
  if(w.status==='expired'&&w.mode==='kill')return btn('Restart new incarnation','restart',w.id,'small');
  return '<span class="muted">Waiting for expiry</span>';
}
function workersView(){
  return head('Workers','Pause and kill have different semantics. Running and cancelling jobs occupy their worker slot until the lease is released.')+
  '<div class="stats">'+[['Workers',data.workers.length],['Online',data.workers.filter(w=>w.status==='online').length],['Paused / killed',data.workers.filter(w=>['paused','killed'].includes(w.status)).length],['Expired',data.workers.filter(w=>w.status==='expired').length]].map(([n,v])=>'<div class="stat"><label>'+n+'</label><strong>'+v+'</strong></div>').join('')+'</div>'+
  panel('Worker inventory',table(['Worker','Status','Last heartbeat','Current job','Lease expiry','Actions'],data.workers.map(w=>row([
    '<strong class="mono">'+w.id+'</strong><div class="secondary">Incarnation '+w.incarnation+' · '+esc(w.zone)+'</div>',badge(w.status)+(w.mode?'<div class="secondary">'+esc(w.mode)+'</div>':''),time(w.lastHeartbeat),
    workerJob(data,w)?link(workerJob(data,w))+badge(workerJob(data,w).state):'—',['paused','killed'].includes(w.status)?Math.max(0,Math.ceil((w.expires-data.now)/1000))+'s remaining':w.status==='expired'?'Expired':'Healthy','<div class="actions">'+workerActions(w)+'</div>'
  ]))))+'<div class="callout"><div><h2>Worker lifecycle</h2><p>Pause stops heartbeats but keeps the same incarnation; it can resume or submit an old result. Kill permanently stops that incarnation; restart is only possible after its lease expires and creates a new incarnation.</p></div></div>';
}
function deadView(){
  const jobs=data.jobs.filter(j=>j.state==='dead');
  return head('Dead-letter queue','Jobs that exhausted their execution-failure or crash budget. Replay creates a new job.')+
  panel('Dead jobs · '+jobs.length,jobs.length?table(['Job','Last error','Budgets','Replay'],jobs.map(j=>row([
    link(j),esc(currentAttempt(j)?.error?.split(':')[0]||'Unknown error'),budget(j),
    replayActive(data,j)?'<a class="link" href="#job/'+replayActive(data,j).id+'">Active replay '+replayActive(data,j).id+'</a><div class="secondary">Replay blocked</div>':btn('Replay job','replay',j.id,'small primary')
  ]))):empty('No dead jobs.'))+'<div class="callout"><div><h2>Replay protection</h2><p>Only one active replay is permitted per original job lineage. A second replay is blocked until that replay becomes succeeded, dead or cancelled. Original attempt history is retained.</p></div></div>'+atLeastOnce;
}
function detail(id){
  const j=getJob(id);if(!j)return head('Job not found','This job does not exist in the current simulated workspace.','<a class="link" href="#jobs">Back to jobs</a>');
  const a=currentAttempt(j),w=workerFor(j),lease=isBusy(j)&&['paused','killed'].includes(w?.status),actions=[];
  if(isBusy(j)&&w?.status==='online'){
    actions.push(btn('Pause worker','pause',w.id),btn('Kill worker','kill',w.id,'danger'));
    if(j.state==='running')actions.push(btn('Complete attempt','complete',id,'primary'),btn('Fail attempt','fail',id));
    if(j.state==='cancelling')actions.push(btn('Confirm cancellation','ack',id,'primary'));
  }
  if(lease&&w.mode==='pause')actions.push(btn('Resume worker','resume',w.id));
  if(ACTIVE.includes(j.state)&&j.state!=='cancelling')actions.push(btn('Cancel job','cancel',id));
  if(j.state==='dead')actions.push(replayActive(data,j)?'<a class="link" href="#job/'+replayActive(data,j).id+'">Replay active: '+replayActive(data,j).id+'</a>':btn('Replay job','replay',id,'primary'));
  return '<a class="link" href="#jobs" style="display:inline-block;margin-bottom:15px">All jobs</a>'+
  head(esc(j.name)+' '+badge(j.state),'<span class="mono">'+esc(j.id)+'</span> · '+esc(j.queue)+' queue · '+priority(j)+' · <strong>May run more than once</strong>'+(j.replayOf?' · Replay of <a class="link" href="#job/'+esc(j.replayOf)+'">'+esc(j.replayOf)+'</a>':''),actions.join(''))+
  (lease?'<section class="callout lease"><div style="flex:1"><div class="eyebrow">WORKER '+(w.mode==='pause'?'PAUSED':'KILLED')+'</div><h2>Job remains '+j.state+'</h2><p>Lease '+a.token+' is still held on '+w.id+'. Expiry in <strong>'+Math.max(0,Math.ceil((w.expires-data.now)/1000))+' seconds</strong>. '+(w.mode==='pause'?'A result can be accepted before expiry if the job is running and the lease matches.':'This killed incarnation will never report again.')+'</p><div class="track"><div class="fill" style="width:'+100*Math.max(0,w.expires-data.now)/HEARTBEAT_TTL+'%"></div></div></div></section>':'')+
  (j.state==='cancelling'?'<section class="callout"><div><h2>Cancellation pending</h2><p>The active worker slot is held. The scheduler rejects results until the worker confirms cancellation or its lease expires.</p></div></section>':'')+
  '<div class="grid">'+panel('Attempt history','<div class="timeline">'+(j.attempts.length?[...j.attempts].reverse().map(a=>'<article class="attempt"><div class="attempt-title"><strong>Attempt '+a.number+' <span class="muted mono" style="font-size:12px">lease '+a.token+'</span></strong>'+badge(a.result)+'</div><dl class="key-values">'+kv('Worker','<span class="mono">'+esc(a.worker)+'</span> · incarnation '+a.incarnation)+kv('Started',date(a.start))+kv('Finished',a.end?date(a.end):'In progress')+kv('Result',esc(a.result))+'</dl><div class="secondary">Error: '+(a.error?'<div class="error">'+esc(a.error)+'</div>':'None')+'</div>'+
  (a.canReport?'<div class="attempt-actions">'+btn('Send late result','late',j.id+'|'+a.token,'small')+' <span class="secondary">Send a delayed success packet for lease '+a.token+'.</span></div>':'')+'</article>').join(''):empty('No execution attempts yet.'))+'</div>','<span class="muted mono">'+j.attempts.length+' attempts · '+budget(j)+'</span>')+
  '<div>'+panel('Job configuration','<div class="panel-body"><dl class="key-values">'+kv('State',badge(j.state))+kv('Priority',priority(j))+kv('Queue',esc(j.queue))+kv('Planned time',date(j.plannedAt))+kv('Due time',date(j.due))+kv('Current worker',isBusy(j)?esc(a.worker):'—')+kv('Lease generation',isBusy(j)?a.token:'—')+kv('Failures',j.failures+' / '+j.maxFailures)+kv('Crashes',j.crashes+' / '+j.maxCrashes)+kv('Schedule',esc(j.scheduleId||'One-off'))+'</dl><h3>Payload · simulated</h3><pre>'+esc(JSON.stringify(j.payload,null,2))+'</pre></div>')+
  panel('Execution events','<div class="timeline">'+[...j.events].reverse().map(e=>'<div class="event '+esc(e.kind)+'"><div class="secondary mono">'+time(e.at)+'</div><strong>'+esc(e.title)+'</strong><div class="secondary">'+esc(e.detail)+'</div></div>').join('')+'</div>')+'</div></div>'+atLeastOnce;
}
function route(){return (location.hash.slice(1)||'overview').split('/');}
function render({preserveFocus=false}={}){
  if(document.querySelector('dialog[open]'))return;
  const [page,id]=route(),active=document.activeElement,selection=active?.id==='search'?active.selectionStart:null;
  el('crumb').textContent=page==='job'?'Job detail':({overview:'Overview',jobs:'Jobs',workers:'Workers',dead:'Dead-letter queue'}[page]||'Overview');
  document.querySelectorAll('nav a').forEach(a=>a.classList.toggle('active',a.dataset.page===(page==='job'?'jobs':page)));
  el('dead-count').textContent=count('dead');el('clock').textContent='Demo '+time(data.now);
  el('app').innerHTML=page==='jobs'?jobsView():page==='workers'?workersView():page==='dead'?deadView():page==='job'?detail(id):overview();
  if(preserveFocus&&selection!==null&&el('search')){el('search').focus();el('search').setSelectionRange(selection,selection);}
}
function newDialog(recurring=false){
  const dialog=document.createElement('dialog');
  const common='<label>Job name<input name="name" required maxlength="80" placeholder="e.g. Process shipment"></label><label>Queue<select name="queue"><option>default</option><option>billing</option><option>notifications</option><option>media</option><option>maintenance</option></select></label><label>Priority<select name="priority"><option value="3">P3 · High</option><option value="2" selected>P2 · Normal</option><option value="1">P1 · Low</option></select></label>';
  const timing=recurring?'<label>Interval<select name="interval"><option value="10000">Every 10 seconds</option><option value="30000">Every 30 seconds</option><option value="60000">Every minute</option></select></label><label>Number of occurrences<input name="runs" type="number" min="2" max="10" value="3" required></label>':'<label>Schedule<select name="delay"><option value="0">Now</option><option value="10000">In 10 seconds</option><option value="60000">In 1 minute</option></select></label>';
  dialog.innerHTML='<form><div class="row-between"><h2>'+ (recurring?'Create recurring schedule':'Create simulated job')+'</h2><button type="button" data-close>Close</button></div>'+common+timing+'<label>Failure cap<input name="failures" type="number" min="1" max="5" value="3" required></label><label>Crash cap<input name="crashes" type="number" min="1" max="5" value="2" required></label><button class="primary" type="submit">'+(recurring?'Create schedule':'Create job')+'</button></form>';
  dialog.querySelector('[data-close]').onclick=()=>dialog.close();
  dialog.addEventListener('close',()=>{dialog.remove();render();});
  dialog.querySelector('form').onsubmit=e=>{e.preventDefault();const f=new FormData(e.target),name=String(f.get('name')).trim();if(!name)return;
    const opts={name,queue:f.get('queue'),priority:Number(f.get('priority')),maxFailures:Number(f.get('failures')),maxCrashes:Number(f.get('crashes'))},now=Date.now();
    if(recurring){createSchedule(data,{...opts,interval:Number(f.get('interval')),runs:Number(f.get('runs'))},now);location.hash='jobs';notify('Recurring schedule created');}
    else{const j=createJob(data,name,opts.queue,Number(f.get('delay')),opts.priority,opts.maxFailures,opts.maxCrashes,now);location.hash='job/'+j.id;notify('Simulated job created');}
    save();dialog.close();
  };
  document.body.append(dialog);dialog.showModal();
}
document.addEventListener('click',e=>{
  const stat=e.target.closest('[data-filter]');if(stat){filter=stat.dataset.filter==='dead'?'all':stat.dataset.filter;search='';queueFilter='all';if(location.hash==='#jobs')render();}
  const b=e.target.closest('[data-action]');if(!b)return;const {action,id}=b.dataset,j=getJob(id),now=Date.now();
  if(action==='new'||action==='schedule'){newDialog(action==='schedule');return;}
  if(action==='kill'||action==='pause'){
    const w=data.workers.find(w=>w.id===id),job=workerJob(data,w);
    const ok=action==='kill'?kill(data,id,now):pause(data,id,now);
    if(ok){if(job)location.hash='job/'+job.id;notify(id+' '+(action==='kill'?'killed':'paused')+'; lease expires after 8 seconds.');}
  }
  if(action==='resume'){if(resume(data,id,now))notify(id+' resumed.');}
  if(action==='restart'){if(restart(data,id,now))notify(id+' restarted with a fresh incarnation.');}
  if(action==='complete'||action==='fail'){const a=j&&currentAttempt(j);if(a)acceptResult(data,j,a.worker,a.token,action==='complete'?'succeeded':'failed',now,action==='fail'?'SIMULATED_ERROR: upstream returned 503':null,a.incarnation);}
  if(action==='late'){const [jobId,token]=id.split('|'),job=getJob(jobId);if(job){const accepted=sendLate(data,job,Number(token),now);notify(accepted?'Matching active lease: result accepted.':'Result rejected: no matching running lease.');}}
  if(action==='cancel'&&j){cancel(data,j,now);notify(j.state==='cancelling'?'Cancellation requested; worker remains busy.':'Job cancelled.');}
  if(action==='ack'&&j){const a=currentAttempt(j);if(confirmCancel(data,j,now,a.worker,a.token))notify('Cancellation confirmed. Slot released.');}
  if(action==='replay'&&j){const copy=replay(data,j,now);if(copy){location.hash='job/'+copy.id;notify('New replay job created: '+copy.id);}else notify('Replay blocked: an existing replay is active.');}
  tick(data,now);save();render();
});
document.addEventListener('input',e=>{if(e.target.id==='search'){search=e.target.value;render({preserveFocus:true});}});
document.addEventListener('change',e=>{if(e.target.id==='filter'){filter=e.target.value;render();}if(e.target.id==='queue-filter'){queueFilter=e.target.value;render();}});
el('reset').onclick=()=>{if(confirm('Reset all simulated jobs, workers and schedules?')){data=seed();filter='all';search='';queueFilter='all';tick(data,Date.now());save();location.hash='overview';render();notify('Simulation reset');}};
window.addEventListener('hashchange',()=>{render();window.scrollTo(0,0);});
tick(data,Date.now());render();save();
setInterval(()=>{
  const prev=JSON.stringify([data.jobs,data.schedules]),oldWorkers=data.workers.map(w=>w.status).join(',');
  tick(data,Date.now());save();el('clock').textContent='Demo '+time(data.now);
  if(prev!==JSON.stringify([data.jobs,data.schedules])||oldWorkers!==data.workers.map(w=>w.status).join(',')||data.workers.some(w=>['paused','killed'].includes(w.status))||route()[0]==='workers')render({preserveFocus:true});
},500);
