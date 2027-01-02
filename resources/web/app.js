"use strict";
const $=id=>document.getElementById(id);
const esc=x=>String(x??"").replace(/[&<>"']/g,c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[c]));
const icons={
home:"M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z",
agent:"M4 6h16v13H4z M12 2v4 M8 11v2 M16 11v2 M2 10v5 M22 10v5 M9 16h6",
people:"M9 12a4 4 0 1 1 0-8 4 4 0 1 1 0 8 M2 21v-2a6 5 0 0 1 6-5h2a6 5 0 0 1 6 5v2 M16 5a4 4 0 0 1 0 7 M18 15q4 1 4 6",
config:"M3 6h7 M14 6h7 M10 4h4v4h-4z M3 17h3 M10 17h11 M6 15h4v4H6z",
logout:"M11 3H4v18h7 M9 12h12 M16 7l5 5-5 5",arrow:"M4 12h16 M14 6l6 6-6 6",
box:"M12 2 2 7v10l10 5 10-5V7z M2 7l10 5 10-5 M12 12v10 M7 4.5l10 5V13",
refresh:"M20 12a8 8 0 1 1-2-5 M19 2v6h-6",pulse:"M2 12h5l3-8 4 16 3-8h5",queue:"M4 5h16 M4 12h16 M4 19h11"
};
const icon=n=>'<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-linecap="round" stroke-linejoin="round" stroke-width="1.8"><path d="'+icons[n]+'"/></svg>';
document.querySelectorAll('[data-i]').forEach(i=>i.innerHTML=icon(i.dataset.i));
let state,stream,tab="home",selected=0,watch=0,toastTimer,fleet={players:0,workers:[],activeDeliveries:0},roster=[],signed=false;
let follow=new Map(),pending=0;
const active=t=>["running","queue","shipping"].includes(t.phase);
const time=t=>new Date(t).toLocaleTimeString('zh-CN',{hour12:false});
const phaseNames={running:"模型请求",queue:"排队中",done:"完成",shipping:"配送中",error:"失败",cancelled:"已取消"};
const origins={web:"Web 对话",agent:"模型备料",plan:"清单校验",delivery:"协作配送",chat:"聊天备料",team_chat:"聊天派单",start:"投影备料",team_start:"投影派单"};
const show=(name,visible)=>$(name).hidden=!visible;
function notice(msg){$("toast").textContent=msg;show("toast",true);clearTimeout(toastTimer);toastTimer=setTimeout(()=>show("toast",false),4100)}
function signout(){
 signed=false;stream?.close();$("modal").close();$("token").value=$("key").value=$("prompt").value="";state=null;roster=[];follow.clear();selected=watch=0;
 show("login",true);show("app",false);$("token").focus()
}
async function api(path,body){
 const res=await fetch('/api/'+path,body===undefined?{cache:"no-store"}:{method:"POST",headers:{"Content-Type":"application/json","X-BoxCrew":"1"},body:JSON.stringify(body)});
 const data=await res.json();
 if(!res.ok){if(res.status===401&&path!=="login")signout();throw Error(data.error||"请求失败")}
 return data
}
async function attempt(fn){try{await fn()}catch(e){if($('modal').open)$('modal').close();notice(e.message)}}
async function fleetUpdate(){if(!signed)return;try{fleet=await api("fleet");if(signed)overview()}catch{}}
async function start(){
 state=await api('state');signed=true;show('login',false);show('app',true);
 $("version").textContent="BoxCrew  /  "+state.version;fill(state.config);page("home");fleetUpdate();
 stream?.close();stream=new EventSource('/api/events');
 stream.onmessage=ev=>{
   if(!signed)return;
   const {ids,changed,...stats}=JSON.parse(ev.data),byId=new Map(state.tasks.map(t=>[t.id,t]));
   for(const t of changed)byId.set(t.id,t);
   state={...stats,tasks:ids.map(id=>byId.get(id)).filter(Boolean)};
   $("live").className="pill ok";$("live").innerHTML="<span></span>实时连接";render()};
 stream.onerror=()=>{if(!signed)return;$("live").className="pill queue";$("live").innerHTML="<span></span>正在重连";api('state').catch(()=>{})}
}
$("sign").onsubmit=e=>{e.preventDefault();attempt(async()=>{let key=$("token").value;$("token").value="";await api("login",{token:key});key="";await start()})};
$("logout").onclick=()=>attempt(async()=>{await api("logout",{});signout()});
function page(n){
 tab=n;document.querySelectorAll("section").forEach(s=>s.hidden=s.id!==n);
 for(const b of document.querySelectorAll('[data-tab]')){b.classList.toggle("selected",b.dataset.tab===n);if(b.dataset.tab===n)$("title").textContent=b.textContent}
 $("kicker").textContent=({home:"OVERVIEW",agent:"AGENT",people:"ACCESS",settings:"PROVIDER"})[n];
 if(n==="people")attempt(loadRoster);render()
}
document.querySelectorAll('[data-tab],[data-go]').forEach(b=>b.onclick=()=>page(b.dataset.tab||b.dataset.go));
function overview(){
 if(!state||tab!=="home")return;
 $("stats").innerHTML=[["运行请求",state.running+" / "+state.config.parallel,"pulse"],["等待调度",state.queued,"queue"],["在线玩家",fleet.players,"people"],["假人 / 接单账号",fleet.workers.length+" / "+(fleet.clients||[]).length,"agent"]].map(([t,n,ic])=>'<div class="metric"><div class="bar">'+t+'<i>'+icon(ic)+'</i></div><strong>'+esc(n)+'</strong></div>').join('');
 show("tip",!state.config.ready);
 const q=$("filter").value.toLowerCase(),filter=$("phase").value;
 const rows=state.tasks.filter(t=>(!filter||(filter==="active"?active(t):t.phase===filter))&&[t.id,t.user,t.prompt,t.label].join(" ").toLowerCase().includes(q));
 $("records").innerHTML=rows.map(t=>'<tr><td><b>#'+t.id+' · '+origins[t.origin]+'</b><small>'+esc(t.prompt.slice(0,24))+'</small></td><td>'+esc(t.user)+'</td><td><span class="badge '+t.phase+'">'+phaseNames[t.phase]+'</span> <div>'+esc(t.label)+'</div></td><td>'+(((active(t)?Date.now():t.updated)-t.time)/1000).toFixed(1)+'s</td><td class="time">'+time(t.time)+'</td><td><button class="sub" data-detail="'+t.id+'">详情</button></td></tr>').join('');
 show("noJobs",!rows.length);$("jobCount").textContent="显示 "+rows.length+" 条 · 内存保留最近 80 条记录"
}
$("phase").onchange=$("filter").oninput=overview;
function get(id){return state.tasks.find(t=>t.id===id)}
function cancelBtn(t){return active(t)?'<button class="danger" data-stop="'+t.id+'">取消任务</button>':""}
function detail(id){
 const t=get(id);if(!t)return;
 watch=id;$("modalTitle").textContent="#"+id+" · "+origins[t.origin];
 $("detail").innerHTML='<small>'+esc(t.user)+' · '+time(t.time)+'</small><div class="bubble">'+esc(t.prompt)+'</div><ol class="timeline">'+t.steps.map(s=>'<li>'+esc(s)+'</li>').join('')+'</ol><b>'+esc(t.label)+'</b><div class="answer">'+esc(t.text)+'</div>'+cancelBtn(t);
 if(!$("modal").open)$("modal").showModal()
}
$("close").onclick=()=>$("modal").close();$("modal").onclose=()=>watch=0;
function chat(){
 if(tab!=="agent")return;
 $("sessions").innerHTML=state.tasks.filter(t=>t.origin==="web").map(t=>'<button data-chat="'+t.id+'" class="'+(selected===t.id?'selectedItem':'')+'">'+esc(t.prompt)+'<small>'+time(t.time)+' · '+phaseNames[t.phase]+'</small></button>').join("");
 const t=get(selected);let list=[],cur=t;
 for(let i=0;cur&&i<5;i++){list.unshift(cur);cur=get(follow.get(cur.id))}
 const messages=$("messages");const pin=messages.scrollHeight-messages.scrollTop-messages.clientHeight<90;
 messages.innerHTML=list.length?list.map(x=>'<div class="bubble">'+esc(x.prompt)+'</div><small>'+esc(x.label)+'</small><div class="answer">'+esc(x.text)+'</div>'+cancelBtn(x)).join(''):
 '<div class="empty"><i>'+icon("agent")+'</i><b>调度助手</b><p>使用服务器实时数据分析当前任务。</p><button class="idea">检查服务器状态，哪些假人在线？</button><button class="idea">查看任务队列，分析当前调度负载。</button></div>';
 if(pin)messages.scrollTop=messages.scrollHeight;
 $("send").querySelector("button").disabled=!!pending;
 $("send").querySelector("button").innerHTML=(t&&active(t)?"并发发送":"发送")+' <i>'+icon('arrow')+'</i>'
}
$("new").onclick=()=>{selected=0;chat();$("prompt").focus()};
$("prompt").onkeydown=e=>{if(e.key==="Enter"&&!e.shiftKey&&!e.isComposing){e.preventDefault();$("send").requestSubmit()}};
$("send").onsubmit=e=>{e.preventDefault();if(pending)return;attempt(async()=>{
 let t=get(selected),parent=t?.phase==="done"?selected:0;pending=1;chat();
 try{let v=await api("ask",{prompt:$("prompt").value,parent});$("prompt").value="";follow.set(v.id,parent);selected=v.id;state=await api("state")}
 finally{pending=0;chat()}
})};
function render(){if(!state)return;overview();chat();if(watch&&$("modal").open)detail(watch)}
function fill(cfg){
 for(const n of ["base","model","parallel"])$(n).value=cfg[n];
 for(const n of ["tools","stream","teleport"])$(n).checked=cfg[n];
 $("key").value="";$("clear").checked=false;$("cfgStatus").textContent=cfg.ready?"已配置":"待配置";$("cfgStatus").className=cfg.ready?"badge ok":"badge queue";
 $("keyStatus").textContent=cfg.hasKey?"密钥已保存，留空保持不变":"尚未保存密钥"
}
function form(){return {model:$("model").value.trim(),base:$("base").value.trim(),key:$("key").value.trim(),parallel:Number($("parallel").value),tools:$("tools").checked,stream:$("stream").checked,teleport:$("teleport").checked,clear:$("clear").checked}}
$("base").oninput=()=>{$("key").value="";show("models",false);$("keyStatus").textContent="地址变更，需重新填写密钥"};
$("pull").onclick=()=>attempt(async()=>{
 $("pull").disabled=true;try{
 const ids=await api("models",form());$("models").replaceChildren(new Option("选择可用模型（"+ids.length+"）",""),...ids.map(id=>new Option(id,id)));
 show("models",true);if(ids.includes($("model").value))$("models").value=$("model").value;
 else if(ids.length===1){$("models").value=ids[0];$("model").value=ids[0]}
 notice("已拉取 "+ids.length+" 个模型")
 }finally{$("pull").disabled=false}
});
$("models").onchange=()=>{if($("models").value)$("model").value=$("models").value};
$("config").onsubmit=e=>{e.preventDefault();attempt(async()=>{
 const d=form();if(d.key&&d.clear)throw Error("请取消勾选清除原密钥");
 const cfg=await api("provider",d);state.config=cfg;fill(cfg);notice("设置已保存，新任务立即生效")
})};
async function loadRoster(){roster=await api("players");drawRoster()}
$("refresh").onclick=()=>attempt(loadRoster);$("find").oninput=drawRoster;
function drawRoster(){
 const list=roster.filter(r=>(r.name+" "+r.uuid).toLowerCase().includes($("find").value.toLowerCase()));
 $("roster").innerHTML=list.map(r=>'<tr><td><b>'+esc(r.name)+'</b><small class="mono">'+esc(r.uuid)+'</small></td><td><span class="badge '+(r.online==="true"?"ok":"")+'">'+(r.worker==="true"?"接管中":r.online==="true"?"在线":"离线")+'</span></td><td>'+esc(r.role)+'</td><td>'+(r.mode==="OP"?'原版 OP':'<button class="sub" data-edit="'+esc(r.uuid)+'">调整权限</button>')+'</td></tr>').join("");
 show("noPlayers",!list.length)
}
function edit(id){
 const r=roster.find(p=>p.uuid===id);if(!r)return;
 watch=0;$("modalTitle").textContent="调整权限 · "+r.name;
 $("detail").innerHTML='<p>变更权限会停止该玩家进行中的调度和配送。</p><label for="mode">设置权限</label><select id="mode"><option value="STORAGE">授权全服普通仓储</option><option value="MACHINES">授权全服仓储与设备</option><option value="DENY">撤销全部权限</option><option value="DEFAULT">恢复默认规则</option></select><div class="end"><button class="primary" id="apply">确认更改</button></div>';
 $("mode").value=r.mode;$("modal").showModal();
 $("apply").onclick=()=>attempt(async()=>{const res=await api('permission',{who:id,mode:$('mode').value});$("modal").close();notice(res);await loadRoster()})
}
document.addEventListener("click",e=>{
 const b=e.target.closest("button");if(!b)return;
 const d=b.dataset;
 if(d.detail)detail(+d.detail);
 if(d.chat){selected=+d.chat;chat()}
 if(d.stop)attempt(async()=>{await api("cancel",{id:+d.stop});notice("已请求取消")});
 if(d.edit)edit(d.edit);
 if(b.classList.contains("idea")){$("prompt").value=b.textContent;$("prompt").focus()}
});
setInterval(fleetUpdate,12000);
start().catch(()=>signout());
