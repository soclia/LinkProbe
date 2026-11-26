'use strict';

// 页面只展示真实 API 数据；异步操作标志用于防止重复点击，不代替后端校验和限流。
const $ = id => document.getElementById(id);
// 主机名、错误消息等都可能来自外部输入，拼接到 HTML 前必须转义。
const esc = value => String(value ?? '').replace(/[&<>"']/g, char => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[char]));
const formatTime = value => value ? new Date(value).toLocaleString('zh-CN',{hour12:false}) : '—';
const labels = {QUEUED:'排队中',RUNNING:'执行中',COMPLETED:'已完成',OPEN:'可连接',REFUSED:'连接被拒绝',TIMEOUT:'超时',DNS_ERROR:'域名解析失败',NETWORK_ERROR:'网络错误',DNS_BUSY:'解析繁忙',WORKER_LOST:'执行进程丢失',INTERRUPTED:'已中断',INTERNAL_ERROR:'内部错误'};
const tag = value => `<span class="tag ${['OPEN','COMPLETED'].includes(value)?'good':['QUEUED','RUNNING'].includes(value)?'pending':'bad'}">${esc(labels[value]||value)}</span>`;
const state = {task:null,system:null,submitting:false,saving:false,testing:false,settingsLoaded:false};

function notice(id,message,type='') {$(id).textContent=message;$(id).className=`notice ${type}`;$(id).hidden=false;}

async function api(path,options={},record=true) {
  // 手动操作保留最近响应，自动轮询不覆盖它；独立超时避免服务重启时一直等待。
  const start=performance.now();
  let result;
  try {
    const response=await fetch(path,{cache:'no-store',...options,signal:AbortSignal.timeout(8000)});
    const text=await response.text();
    let body;try{body=JSON.parse(text);}catch{body={message:text};}
    result={status:response.status,body,retryAfter:response.headers.get('Retry-After'),ms:Math.round(performance.now()-start)};
  } catch {result={status:0,body:{message:'服务暂时无法连接，请稍后重试。'},ms:Math.round(performance.now()-start)};}
  if(record) $('response-body').textContent=`${options.method||'GET'} ${path}\nHTTP ${result.status||'连接失败'} · ${result.ms}ms${result.retryAfter?'\nRetry-After: '+result.retryAfter+'s':''}\n\n${JSON.stringify(result.body,null,2)}`;
  return result;
}

function errorText(result) {
  const message=result.body.code==='RATE_LIMITED'?'提交过快，已被限流':result.body.code==='BATCH_EXCEEDS_CAPACITY'?'本批目标数超过桶容量，请拆分或调大容量':result.body.code==='QUEUE_FULL'?'探测队列已满':result.body.message||result.body.code||'请求失败';
  const details=result.body.details?.length?' · '+result.body.details.join('；'):'';
  return `${result.status?result.status+' · ':''}${message}${result.retryAfter?'，建议 '+result.retryAfter+' 秒后重试':''}${details}`;
}

async function refreshSystem() {
  const result=await api('/api/v1/system',{},false);
  const online=result.status===200;
  $('connection').textContent=online?'● 服务在线':'服务断开 · 自动重连';
  $('connection').className=`connection ${online?'online':'offline'}`;
  if(!online){$('token-status').textContent='暂不可用';return;}
  state.system=result.body;
  const rate=result.body.rateLimit;
  $('token-status').textContent=`令牌 ${Math.floor(rate.availableTokens)} / ${rate.capacity}`;
  $('last-observed').textContent=`更新于 ${formatTime(result.body.observedAt)}`;
}

async function loadSettings() {
  const result=await api('/api/v1/rate-limit',{},false);
  if(result.status!==200){notice('settings-notice',errorText(result),'error');return;}
  // 配置仅初始化时回填，持续轮询不会覆盖用户正在编辑、尚未保存的输入。
  $('rate-input').value=result.body.permitsPerSecond;
  $('capacity-input').value=result.body.burstCapacity;
  $('rate-input').disabled=false;$('capacity-input').disabled=false;$('save-rate').disabled=false;
  state.settingsLoaded=true;
  notice('settings-notice','保存后立即生效，重启后保留。');
}

function parseTargets() {
  const lines=$('targets-input').value.split(/\r?\n/).map(line=>line.trim()).filter(Boolean);
  if(!lines.length||lines.length>100)throw new Error('每批需要 1~100 个目标。');
  return lines.map((line,index)=>{
    // 使用最后一个冒号分隔端口，兼容 [::1]:443 及无方括号 IPv6 输入。
    const colon=line.lastIndexOf(':');
    let host=line.slice(0,colon);const portText=line.slice(colon+1),port=Number(portText);
    if(host.startsWith('[')&&host.endsWith(']'))host=host.slice(1,-1);
    if(colon<=0||!host||!/^\d+$/.test(portText)||!Number.isInteger(port)||port<1||port>65535)
      throw new Error(`第 ${index+1} 行格式错误，请填写地址:端口，例如 db:5432。`);
    return {host,port};
  });
}

async function submit() {
  if(state.submitting)return;
  let targets,timeoutMs;
  try{targets=parseTargets();timeoutMs=Number($('timeout-input').value);if(!Number.isInteger(timeoutMs)||timeoutMs<100||timeoutMs>5000)throw new Error('超时应为 100~5000 毫秒。');}
  catch(error){notice('submit-notice',error.message,'error');return;}
  state.submitting=true;$('submit-button').disabled=true;
  notice('submit-notice','正在提交…');
  try{
    const result=await api('/api/v1/probe-tasks',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({targets,timeoutMs})});
    // 202 只代表整批持久化接收；目标是否能连接要继续查询后台结果。
    if(result.status!==202){notice('submit-notice',errorText(result),'error');return;}
    notice('submit-notice',`已接收 ${targets.length} 个目标，后台执行中。`,'good');
    await loadTask(result.body.taskId,false);
    await Promise.all([refreshSystem(),refreshHistory()]);
  }finally{state.submitting=false;$('submit-button').disabled=false;}
}

async function loadTask(id,record=true) {
  if(!/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/i.test(id)){notice('submit-notice','请填写完整的任务 ID。','error');return;}
  const result=await api(`/api/v1/probe-tasks/${id}`,{},record);
  if(result.status!==200){notice('submit-notice',errorText(result),'error');return;}
  state.task=result.body;$('task-id-input').value=id;
  // 将任务 ID 写入地址，刷新或分享链接后仍可从数据库重新查询该任务。
  const url=new URL(location.href);url.search='';url.searchParams.set('task',id);history.replaceState(null,'',url);
  renderTask();
}

function renderTask() {
  const task=state.task;if(!task)return;
  $('task-empty').hidden=true;$('task-content').hidden=false;
  $('task-status').textContent=labels[task.status]||task.status;$('task-status').className=`tag ${task.status==='COMPLETED'?'good':'pending'}`;
  $('task-summary').textContent=`成功 ${task.succeeded} · 失败 ${task.failed}`;
  $('task-progress').textContent=`${task.completed} / ${task.total} 已完成`;
  $('task-progress-bar').style.width=`${task.completed/task.total*100}%`;
  $('results-body').innerHTML=task.targets.map(target=>`<tr><td class="mono">${esc(target.host.includes(':')?'['+target.host+']':target.host)}:${target.port}</td><td>${tag(target.outcome||target.status)}${target.outcome?`<small class="mono">${esc(target.outcome)}</small>`:''}${target.leaseUntil?`<small>租约剩余 ${Math.max(0,Math.ceil((Date.parse(target.leaseUntil)-Date.now())/1000))}s</small>`:''}${target.errorMessage?`<small>${esc(target.errorMessage)}</small>`:''}</td><td class="mono">${target.durationMs===null?'—':target.durationMs+'ms'}</td><td class="mono">${target.attempts}</td></tr>`).join('');
  $('task-caption').textContent=`创建于 ${formatTime(task.createdAt)} · ${task.taskId}`;
}

async function refreshHistory() {
  const result=await api('/api/v1/probe-tasks?limit=8',{},false);
  if(result.status!==200){$('history-list').innerHTML='<p class="hint">暂时无法读取任务历史。</p>';return;}
  $('history-list').innerHTML=result.body.length?result.body.map(task=>`<div class="history-item" role="button" tabindex="0" data-task="${esc(task.taskId)}"><div><code>${esc(task.taskId)}</code><br><small>${esc(formatTime(task.createdAt))}</small></div><span>${tag(task.status)}</span><span>${task.completed} / ${task.total} 完成</span></div>`).join(''):'<p class="hint">暂无历史任务。</p>';
}

async function saveSettings() {
  if(state.saving)return;
  const permitsPerSecond=Number($('rate-input').value),burstCapacity=Number($('capacity-input').value);
  if(!Number.isInteger(permitsPerSecond)||permitsPerSecond<1||permitsPerSecond>100000||!Number.isInteger(burstCapacity)||burstCapacity<1||burstCapacity>100000){notice('settings-notice','每秒目标数和突发容量均应为 1~100000。','error');return;}
  state.saving=true;$('save-rate').disabled=true;
  try{
    const result=await api('/api/v1/rate-limit',{method:'PUT',headers:{'Content-Type':'application/json'},body:JSON.stringify({permitsPerSecond,burstCapacity})});
    if(result.status!==200){notice('settings-notice',errorText(result),'error');return;}
    // 以后端确认的配置作为生效依据，写库失败时不显示保存成功。
    notice('settings-notice',`已保存：${result.body.permitsPerSecond} 个目标/秒，突发容量 ${result.body.burstCapacity}。`,'good');
    await refreshSystem();
  }finally{state.saving=false;$('save-rate').disabled=false;}
}

async function testRateLimit() {
  // 容量 5、补充 2/s 时，用 6 次单目标请求演示突发拒绝，避免批量造出大量测试数据。
  if(state.testing)return;
  state.testing=true;$('test-rate').disabled=true;
  notice('rate-test-notice','正在并发提交 6 次请求，每次 1 个 db:1 目标…');
  try{
    const body=JSON.stringify({targets:[{host:'db',port:1}],timeoutMs:1000});
    const results=await Promise.all(Array.from({length:6},()=>api('/api/v1/probe-tasks',{method:'POST',headers:{'Content-Type':'application/json'},body},false)));
    const accepted=results.filter(r=>r.status===202),limited=results.filter(r=>r.status===429);
    const other=6-accepted.length-limited.length;
    notice('rate-test-notice',`已接收 ${accepted.length} 批，限流 429：${limited.length} 批，其他错误：${other}。${limited.length?'': '当前额度充足，未触发限流。'}`,other?'error':limited.length?'good':'warn');
    $('response-body').textContent=JSON.stringify(results.map(r=>({httpStatus:r.status,retryAfter:r.retryAfter,body:r.body})),null,2);
    if(accepted.length)await loadTask(accepted[0].body.taskId,false);
    await Promise.all([refreshSystem(),refreshHistory()]);
  }finally{state.testing=false;$('test-rate').disabled=false;}
}

$('probe-form').addEventListener('submit',event=>{event.preventDefault();submit();});
$('query-form').addEventListener('submit',event=>{event.preventDefault();loadTask($('task-id-input').value.trim());});
$('rate-form').addEventListener('submit',event=>{event.preventDefault();saveSettings();});
$('fill-demo').addEventListener('click',()=>{$('targets-input').value='db:5432\ndb:1';});
$('test-rate').addEventListener('click',testRateLimit);
$('history-list').addEventListener('click',event=>{const target=event.target.closest('[data-task]');if(target)loadTask(target.dataset.task);});
$('history-list').addEventListener('keydown',event=>{if(['Enter',' '].includes(event.key)){const target=event.target.closest('[data-task]');if(target){event.preventDefault();loadTask(target.dataset.task);}}});

async function poll() {
  try{
    const tasks=[refreshSystem()];
    if(!state.settingsLoaded)tasks.push(loadSettings());
    if($('history-panel').open)tasks.push(refreshHistory());
    if(state.task&&state.task.status!=='COMPLETED'){
      const id=state.task.taskId;
      // 请求返回时用户可能已切换任务，只更新仍被选中的任务，防止旧响应覆盖新结果。
      tasks.push(api(`/api/v1/probe-tasks/${id}`,{},false).then(result=>{if(result.status===200&&state.task?.taskId===id){state.task=result.body;renderTask();}}));
    }
    await Promise.all(tasks);
  // 上一轮结束后才安排下一轮，服务变慢时不会不断堆积重叠轮询。
  }finally{setTimeout(poll,1500);}
}

async function init() {
  const taskId=new URLSearchParams(location.search).get('task');
  await Promise.all([refreshSystem(),loadSettings(),refreshHistory()]);
  if(taskId)await loadTask(taskId);
  poll();
}
init();
