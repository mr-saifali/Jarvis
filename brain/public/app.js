/* J.A.R.V.I.S. Command Center — Research-Backed Redesign */
const DEFAULT_APK_URL = "https://github.com/mr-saifali/Jarvis/releases/download/latest/jarvis-agent.apk";
const state = { data: null, selectedDeviceId: "auto", activePage: "chat", toastTimer: null, chatHistory: [] };
const $ = (s) => document.querySelector(s);
const $$ = (s) => Array.from(document.querySelectorAll(s));
function esc(s) { return String(s ?? "").replace(/&/g,"&amp;").replace(/</g,"&lt;").replace(/>/g,"&gt;").replace(/"/g,"&quot;"); }
function fmtTime(iso) { if (!iso) return "--:--"; const d = new Date(iso); return isNaN(d) ? "--:--" : d.toLocaleTimeString([], {hour:"2-digit",minute:"2-digit"}); }
function showToast(msg) { const el=$("#toast"); if(!el) return; el.textContent=msg; el.classList.remove("hidden"); clearTimeout(state.toastTimer); state.toastTimer=setTimeout(()=>el.classList.add("hidden"),3000); }

function applySavedTheme() {
  const saved = localStorage.getItem("jarvis-theme");
  if (saved) document.documentElement.setAttribute("data-theme", saved);
}

let operatorToken = "";
async function api(path, options = {}) {
  const res = await fetch(path, { ...options, headers: { "Content-Type":"application/json", Authorization:`Bearer ${operatorToken}`, ...(options.headers||{}) } });
  const json = await res.json().catch(() => ({}));
  if (!res.ok || json.ok === false) throw new Error(json.error || `Request failed (${res.status})`);
  return json;
}

function getRealDevices() { return (state.data?.devices||[]).filter(d=>d.type!=="simulator"); }
function getSelectedDevice() {
  const devices = state.data?.devices||[];
  if (state.selectedDeviceId && state.selectedDeviceId !== "auto") { const e=devices.find(d=>d.id===state.selectedDeviceId); if(e) return e; }
  return devices.find(d=>d.type!=="simulator"&&d.online) || devices.find(d=>d.type!=="simulator") || devices[0] || null;
}
function syncApkLinks() { const u=state.data?.apkUrl||DEFAULT_APK_URL; $$(".apk-download-link").forEach(a=>a.setAttribute("href",u)); }

/* ── KPI Strip (F-pattern: top row updates live) ── */
function renderKPIs() {
  const active = getSelectedDevice();
  const tel = active?.telemetry || {};
  const bat = $("#kpi-battery");
  if (bat) {
    bat.textContent = typeof tel.battery === "number" ? `${tel.battery}%` : "--%";
    bat.style.color = typeof tel.battery === "number" && tel.battery < 20 ? "var(--red)" : "";
  }
  const dev = $("#kpi-device");
  if (dev) dev.textContent = active ? (active.type === "simulator" ? "Test Phone" : active.name || "Android") : "No device";

  const models = $("#kpi-models");
  const cmds = $("#kpi-commands");
  if (models) models.textContent = state.data?.llmProviders?.length || "--";
  if (cmds) cmds.textContent = (state.data?.commands || []).length;
}

/* ── Device UI ── */
function renderDeviceUI() {
  const devices=state.data?.devices||[], real=getRealDevices(), active=getSelectedDevice();
  const select=$("#device-selector");
  if(select) select.innerHTML=[`<option value="auto" ${state.selectedDeviceId==="auto"?"selected":""}>Auto (${real.length>0?"Real Phone":"Test Phone"})</option>`,...devices.map(d=>`<option value="${esc(d.id)}" ${d.id===state.selectedDeviceId?"selected":""}>${esc(d.name)} (${d.type==="simulator"?"Test":d.online?"Online":"Offline"})</option>`)].join("");
  const hasReal=real.length>0;
  $("#setup-callout").classList.toggle("hidden",hasReal);
  $("#real-phone-strip").classList.toggle("hidden",!active);
  const pill=$("#device-online-pill");
  if(active){
    const isReal=active.type!=="simulator";
    $("#active-device-summary").textContent=isReal?`Connected to ${active.name} (${active.model||"Android"})`:"No real phone paired — running on Virtual Test Phone.";
    pill.textContent=active.online?(isReal?"Phone Online":"Test Mode"):"Phone Offline";
    pill.classList.toggle("online",!!(active.online&&isReal));
    const tel=active.telemetry||{};
    $("#strip-name").textContent=active.name||"Android";
    $("#strip-battery").textContent=typeof tel.battery==="number"?`${tel.battery}%${tel.charging?" ⚡":""}`:"--%";
    $("#strip-volume").textContent=typeof tel.volume==="number"?`${tel.volume}%`:"--%";
    $("#strip-brightness").textContent=typeof tel.brightness==="number"?`${tel.brightness}%`:"--%";
    $("#strip-dnd").textContent=tel.dnd?"On":"Off";
    $("#strip-lock").textContent=tel.locked?"Locked":"Unlocked";
    if(typeof tel.brightness==="number"){ $("#quick-brightness").value=tel.brightness; $("#quick-bright-val").textContent=`${tel.brightness}%`; }
    if(typeof tel.volume==="number"){ $("#quick-volume").value=tel.volume; $("#quick-vol-val").textContent=`${tel.volume}%`; }
  }
  renderKPIs();
}

function renderHeaderAndConnectInfo() {
  const s=state.data?.settings; if(!s) return;
  $("#safety-toggle").checked=!!s.confirm_sensitive_actions;
  $("#connection-label").textContent="Brain Online";
  $("#status-dot").classList.add("online"); $("#status-dot").classList.remove("offline");
  const origin=window.location.origin, token="<your device token>";
  $("#inline-origin").textContent=origin; $("#inline-token").textContent=token;
  $("#connect-origin").textContent=origin; $("#connect-token").textContent=token;
}

function renderCommands() {
  const cmds=state.data?.commands||[];
  $("#count-cmds").textContent=cmds.length;
  const list=$("#commands-list");
  if(!cmds.length){ list.innerHTML=`<div class="doc-row"><div class="doc-sub">No commands yet. Use the bar above!</div></div>`; return; }
  list.innerHTML=cmds.map(cmd=>{
    const steps=(cmd.actions||[]).map(a=>`<span class="step-pill">${esc(a.label||a.type)} (${esc(a.status||cmd.status)})</span>`).join("");
    const approvals=cmd.status==="awaiting_approval"?`<div class="row-actions"><button class="btn btn-sm btn-success" data-approve="${esc(cmd.id)}">Approve</button><button class="btn btn-sm btn-danger" data-cancel="${esc(cmd.id)}">Cancel</button></div>`:"";
    return `<div class="doc-row"><div class="doc-row-top"><div><div class="doc-title">${esc(cmd.prompt)}</div><div class="doc-sub">${esc(cmd.device_name||cmd.device_id)} &bull; ${fmtTime(cmd.created_at)} &bull; ${esc(cmd.result_message||"")}</div></div><span class="badge badge-${esc(cmd.status)}">${esc(cmd.status.replace("_"," "))}</span></div>${steps?`<div class="step-pills">${steps}</div>`:""}${approvals}</div>`;
  }).join("");
}

function renderTasks() {
  const tasks=state.data?.tasks||[];
  $("#count-tasks").textContent=tasks.length;
  const list=$("#tasks-list");
  if(!tasks.length){ list.innerHTML=`<div class="doc-row"><div class="doc-sub">No schedules yet.</div></div>`; return; }
  list.innerHTML=tasks.map(t=>{
    const sched=t.schedule_type==="cron"?`Cron: ${t.cron_expr}`:t.schedule_type==="interval"?`Every ${t.interval_seconds}s`:`Once at ${fmtTime(t.run_at)}`;
    return `<div class="doc-row"><div class="doc-row-top"><div><div class="doc-title">${esc(t.name)}</div><div class="doc-sub">${esc(sched)} &bull; Runs: ${t.run_count||0}</div></div><span class="badge ${t.enabled?"badge-completed":"badge-cancelled"}">${t.enabled?"active":"paused"}</span></div><div class="row-actions"><button class="btn btn-sm btn-outline" data-toggle-task="${esc(t.id)}">${t.enabled?"Pause":"Resume"}</button><button class="btn btn-sm btn-danger" data-delete-task="${esc(t.id)}">Delete</button></div></div>`;
  }).join("");
}

function previewRecipe() { const sel=$("#recipe-select"); $("#recipe-preview").textContent=state.data?.automationCatalog?.find(r=>r.id===sel.value)?.description||""; }

function renderRules() {
  const recipes=state.data?.automationCatalog||[], sel=$("#recipe-select");
  if(sel.options.length!==recipes.length) sel.replaceChildren(...recipes.map(r=>new Option(`${r.category} · ${r.name}`,r.id)));
  previewRecipe();
  const rules=state.data?.rules||[];
  $("#count-rules").textContent=rules.length;
  const list=$("#rules-list");
  if(!rules.length){ list.innerHTML=`<div class="doc-row"><div class="doc-sub">No automation rules yet.</div></div>`; return; }
  list.innerHTML=rules.map(r=>`<div class="doc-row"><div class="doc-row-top"><div><div class="doc-title">${esc(r.name)}</div><div class="doc-sub">${esc(r.event_type)} &bull; ${esc(JSON.stringify(r.condition))} &bull; Hits: ${r.hit_count||0}</div></div><span class="badge ${r.enabled?"badge-completed":"badge-cancelled"}">${r.enabled?"active":"paused"}</span></div><div class="row-actions"><button class="btn btn-sm btn-outline" data-toggle-rule="${esc(r.id)}">${r.enabled?"Pause":"Resume"}</button><button class="btn btn-sm btn-danger" data-delete-rule="${esc(r.id)}">Delete</button></div></div>`).join("");
}

function renderVault() {
  const vault=state.data?.vault||[];
  $("#count-vault").textContent=vault.length;
  const list=$("#vault-list");
  if(!vault.length){ list.innerHTML=`<div class="doc-row"><div class="doc-sub">No saved notes yet.</div></div>`; return; }
  list.innerHTML=vault.map(v=>`<div class="doc-row"><div class="doc-row-top"><div><div class="doc-title">${esc(v.title)}</div><div class="doc-sub">${esc(v.destination)} &bull; ${fmtTime(v.created_at)}</div></div><span class="badge badge-completed">${esc(v.destination)}</span></div><div class="doc-sub" style="margin-top:8px;white-space:pre-wrap;color:var(--text);">${esc(v.content)}</div></div>`).join("");
}

function renderLogs() {
  const logs=state.data?.logs||[];
  $("#logs-list").innerHTML=logs.length===0?`<div class="doc-sub">No logs yet.</div>`:logs.map(l=>`<div class="log-line"><span class="log-time">${fmtTime(l.created_at)}</span><span class="log-src">[${esc(l.source)}]</span><span class="log-${esc(l.level)}">${esc(l.message)}</span></div>`).join("");
}

function renderAll() {
  if(!state.data) return;
  syncApkLinks(); renderHeaderAndConnectInfo(); renderDeviceUI();
  renderCommands(); renderTasks(); renderRules(); renderVault(); renderLogs();
}

async function refreshState() {
  try { state.data=await api("/api/state"); renderAll(); }
  catch(err) { $("#connection-label").textContent="Brain Offline"; $("#status-dot").classList.remove("online"); $("#status-dot").classList.add("offline"); console.error(err); }
}

async function sendCommand(prompt) {
  const trimmed=prompt.trim(); if(!trimmed) return;
  try {
    const res=await api("/api/command",{method:"POST",body:JSON.stringify({prompt:trimmed,deviceId:state.selectedDeviceId})});
    $("#command-response").textContent=res.summary||"Sent to Jarvis";
    showToast(res.kind==="briefing"?"Briefing ready":res.summary||"Sent to Jarvis");
    $("#command-input").value="";
    await refreshState();
  } catch(err){ showToast(`Error: ${err.message}`); }
}

/* ── Page Switching (Hick: 4 groups in nav) ── */
function switchPage(page) {
  state.activePage=page;
  $$(".nav-item").forEach(b=>b.classList.toggle("active",b.getAttribute("data-page")===page));
  $$(".page").forEach(p=>p.classList.toggle("active",p.id===`page-${page}`));
  $("#sidebar").classList.remove("open"); $("#sidebar-backdrop").classList.add("hidden");
  if(page==="chat") renderKPIs();
  if(page==="memory") loadMemory();
  if(page==="agent") loadAgent();
  if(page==="models") loadModels();
}

function copyText(text,label) {
  if(!navigator.clipboard){ showToast(text); return; }
  navigator.clipboard.writeText(text).then(()=>showToast(`${label} copied`),()=>showToast(text));
}

/* ═══ AI CHAT ═══ */
function addChatMessage(role, content, meta="") {
  const empty=$("#chat-empty"); if(empty) empty.remove();
  const div=document.createElement("div");
  div.className=`chat-msg ${role}`;
  div.innerHTML=`<div class="chat-avatar">${role==="ai"?"J":"U"}</div><div><div class="chat-bubble">${esc(content)}</div>${meta?`<div class="chat-meta">${esc(meta)}</div>`:""}</div>`;
  $("#chat-messages").appendChild(div);
  $("#chat-messages").scrollTop=$("#chat-messages").scrollHeight;
  return div;
}

async function sendChatMessage(message) {
  if(!message.trim()) return;
  state.chatHistory.push({role:"user",content:message});
  addChatMessage("user",message);
  const typingDiv=document.createElement("div");
  typingDiv.className="chat-msg ai"; typingDiv.id="chat-typing";
  typingDiv.innerHTML=`<div class="chat-avatar">J</div><div><div class="chat-bubble"><div class="typing-indicator"><span></span><span></span><span></span></div></div></div>`;
  $("#chat-messages").appendChild(typingDiv);
  $("#chat-messages").scrollTop=$("#chat-messages").scrollHeight;
  try {
    const res=await fetch("/api/chat",{method:"POST",headers:{"Content-Type":"application/json",Authorization:`Bearer ${operatorToken}`},body:JSON.stringify({prompt:message,deviceId:state.selectedDeviceId})});
    const data=await res.json();
    $("#chat-typing")?.remove();
    if(data.ok){
      const meta=[data.provider,data.model].filter(Boolean).join(" · ");
      addChatMessage("ai",data.content,meta);
      state.chatHistory.push({role:"assistant",content:data.content});
    } else addChatMessage("ai",`Error: ${data.error||"Unknown error"}`);
  } catch(err) { $("#chat-typing")?.remove(); addChatMessage("ai",`Connection error: ${err.message}`); }
}

/* ═══ MEMORY ═══ */
async function loadMemory() {
  try {
    const stats=await api("/api/memory/stats");
    const s=stats.stats||{};
    $("#mem-total").textContent=s.total||0;
    $("#mem-facts").textContent=s.byType?.fact||0;
    $("#mem-prefs").textContent=s.byType?.preference||0;
    $("#mem-avg-imp").textContent=(s.avgImportance||0).toFixed(1);
    $("#count-memory").textContent=s.total||0;
    const kpiMem=$("#kpi-memory"); if(kpiMem) kpiMem.textContent=s.total||0;
    const recall=await api("/api/memory/recall",{method:"POST",body:JSON.stringify({query:"",limit:50,minImportance:1,includeConversations:true})});
    const memories=recall.memories||[];
    const grid=$("#memory-grid");
    if(!memories.length){ grid.innerHTML=`<div class="doc-row"><div class="doc-sub">No memories yet. Add one above or chat with Jarvis!</div></div>`; return; }
    grid.innerHTML=memories.map(m=>{
      const impDots=Array.from({length:10},(_,i)=>`<span class="imp-dot ${i<(m.importance||5)?"filled":""}"></span>`).join("");
      return `<div class="memory-card"><button class="mem-delete" data-del-mem="${esc(m.id)}" title="Delete" aria-label="Delete memory">&times;</button><div class="mem-type">${esc(m.type)}</div><div class="mem-content">${esc(m.content)}</div><div class="mem-meta"><div class="mem-importance">${impDots}</div><span>${fmtTime(m.created_at)}</span></div></div>`;
    }).join("");
  } catch(err) { $("#memory-grid").innerHTML=`<div class="doc-row"><div class="doc-sub">Error: ${esc(err.message)}</div></div>`; }
}

/* ═══ AGENT ═══ */
const chatState = { sessionId: null };

async function loadAgent() {
  try {
    const tools=await api("/api/agent/tools");
    $("#agent-tools-count").textContent=tools.total||0;
    $("#tool-grid").innerHTML=(tools.tools||[]).map(t=>`<div class="tool-chip ${t.sensitive?"sensitive":""}"><span>${esc(t.name)}</span><span class="cat">${esc(t.category)}</span></div>`).join("");
    const safety=await api("/api/agent/safety");
    const stats=safety.stats||{};
    $("#agent-safety-level").textContent="Active";
    $("#agent-audit-count").textContent=stats.totalAudited||0;
    $("#agent-blocked-count").textContent=stats.byLevel?.blocked||0;
    const auditLog=safety.auditLog||[];
    $("#agent-audit-log").innerHTML=auditLog.length===0?`<div class="doc-sub">No audit entries yet.</div>`:auditLog.map(a=>`<div class="log-line"><span class="log-time">${fmtTime(a.timestamp)}</span><span class="log-src">[${esc(a.safetyLevel)}]</span><span>${esc(a.action)}: ${esc((a.prompt||"").slice(0,60))}</span></div>`).join("");
    await refreshAgentPage();
  } catch(err) { $("#tool-grid").innerHTML=`<div class="doc-sub">Error: ${esc(err.message)}</div>`; }
}

async function refreshAgentPage() {
  try {
    const [goals, skills, traces] = await Promise.all([
      api("/api/goals").catch(()=>({goals:[]})),
      api("/api/skills").catch(()=>({skills:[]})),
      api("/api/traces").catch(()=>({traces:[]}))
    ]);
    $("#goals-list").innerHTML = (goals.goals||[])
      .map(g=>`<div class="doc-item"><div><strong>${esc(g.title)}</strong> · ${esc(g.status)}<br><span class="helper-text">${(g.milestones||[]).map(m=>esc(m.title)).join(" → ")}</span></div></div>`)
      .join("") || `<div class="doc-sub">No goals yet.</div>`;
    $("#skills-list").innerHTML = (skills.skills||[])
      .map(s=>`<div class="doc-item"><div><strong>${esc(s.name)}</strong> <span class="helper-text">${esc(s.kind)} · ${esc(s.risk)}</span><br><span class="helper-text">${esc(s.description)}</span></div></div>`)
      .join("") || `<div class="doc-sub">No skills registered.</div>`;
    $("#traces-list").innerHTML = (traces.traces||[])
      .slice(0,8)
      .map(t=>`<div class="log-line"><span class="log-src">[${esc(t.route)}/${esc(t.task)}]</span><span>${esc(t.model||"no-model")} · ${t.input_tokens}in/${t.output_tokens}out · $${t.cost_usd}${t.error?" · "+esc(t.error):""}</span></div>`)
      .join("") || `<div class="doc-sub">No model calls yet.</div>`;
  } catch(err) { console.error("Agent page refresh failed:", err); }
}

async function sendJarvisXChat(message) {
  const res = await api("/api/chat/session", {
    method: "POST",
    body: JSON.stringify({ sessionId: chatState.sessionId, message })
  });
  chatState.sessionId = res.sessionId;
  const log = $("#chat-log");
  if (log) {
    log.innerHTML += `<div><strong>You:</strong> ${esc(message)}</div><div><strong>Jarvis:</strong> ${esc(res.reply)}</div>`;
    log.scrollTop = log.scrollHeight;
  }
}

async function runAgent(goal) {
  const resultDiv=$("#agent-result");
  resultDiv.classList.remove("hidden");
  resultDiv.innerHTML=`<div class="typing-indicator"><span></span><span></span><span></span></div> Thinking...`;
  try {
    const res=await api("/api/agent/execute",{method:"POST",body:JSON.stringify({goal,deviceId:state.selectedDeviceId})});
    const stepsHtml=(res.steps||[]).map(s=>{
      if(s.type==="thought") return `<div class="step-pill">💭 ${esc(s.content||"").slice(0,100)}</div>`;
      if(s.type==="action") return `<div class="step-pill">⚡ ${esc(s.tool)}(${esc(JSON.stringify(s.params||{})).slice(0,60)})</div>`;
      if(s.type==="observation") return `<div class="step-pill">👁 ${esc(s.content||"").slice(0,80)}</div>`;
      if(s.type==="final") return `<div class="step-pill" style="border-color:var(--accent);color:var(--accent)">✅ ${esc(s.content||"")}</div>`;
      return "";
    }).join("");
    resultDiv.innerHTML=`<div class="block-title">${res.success?"✅ Completed":"⚠️ Stopped"} — ${esc(res.result||"")}</div><div class="step-pills">${stepsHtml}</div><div class="doc-sub" style="margin-top:8px;">Tokens: ${res.tokensUsed||0} &bull; Steps: ${(res.steps||[]).length}</div>`;
  } catch(err) { resultDiv.innerHTML=`<div class="doc-sub" style="color:var(--red)">Error: ${esc(err.message)}</div>`; }
}

/* ═══ MODELS ═══ */
const PROVIDER_INFO = {
  anthropic:{name:"Anthropic",model:"Claude Opus",role:"Heavy reasoning & planning",icon:"🧠"},
  openai:{name:"OpenAI",model:"GPT-4o",role:"Fast tasks, vision & TTS",icon:"⚡"},
  gemini:{name:"Google",model:"Gemini Flash",role:"Speed & fallback",icon:"🔮"},
  openrouter:{name:"OpenRouter",model:"Multi-model",role:"Fallback gateway",icon:"🌐"},
  fable:{name:"Fable",model:"Custom",role:"Custom model",icon:"✨"}
};

async function loadModels() {
  try {
    const status=await api("/api/llm/status");
    const providers=status.providers||[];
    const kpiModels=$("#kpi-models"); if(kpiModels) kpiModels.textContent=providers.length||"--";
    const grid=$("#model-provider-grid");
    if(!providers.length){ grid.innerHTML=`<div class="doc-row"><div class="doc-sub">No LLM providers configured. Set API keys in .env.</div></div>`; }
    else {
      grid.innerHTML=providers.map(p=>{
        const info=PROVIDER_INFO[p]||{name:p,model:"--",role:"Provider",icon:"🤖"};
        const circuit=status.circuits?.[p];
        const isDown=circuit?.open;
        return `<div class="model-card ${!isDown?"active":""}"><div class="provider-name">${info.icon} ${info.name}</div><div class="model-name">${info.model}</div><div class="model-role">${info.role}</div><div class="model-status ${isDown?"off":"ok"}">${isDown?"Circuit Open":"Active"}${circuit?` (${circuit.failures} failures)`:""}</div></div>`;
      }).join("");
    }
    const budget=status.budget||{};
    const used=budget.dailyTokens||0, limit=budget.dailyLimit||1000000;
    $("#budget-used").textContent=`${used.toLocaleString()} / ${limit.toLocaleString()}`;
    $("#budget-fill").style.width=`${Math.min(100,(used/limit)*100).toFixed(1)}%`;
  } catch(err) { $("#model-provider-grid").innerHTML=`<div class="doc-row"><div class="doc-sub">Error: ${esc(err.message)}</div></div>`; }
}

/* ── Listeners ── */
function setupListeners() {
  $$(".nav-item[data-page]").forEach(btn=>btn.addEventListener("click",()=>switchPage(btn.getAttribute("data-page"))));
  $("#btn-mobile-menu").addEventListener("click",()=>{ $("#sidebar").classList.add("open"); $("#sidebar-backdrop").classList.remove("hidden"); });
  $("#btn-close-menu").addEventListener("click",()=>{ $("#sidebar").classList.remove("open"); $("#sidebar-backdrop").classList.add("hidden"); });
  $("#sidebar-backdrop").addEventListener("click",()=>{ $("#sidebar").classList.remove("open"); $("#sidebar-backdrop").classList.add("hidden"); });

  $("#chat-form").addEventListener("submit",e=>{ e.preventDefault(); const inp=$("#chat-input"); const msg=inp.value; inp.value=""; sendChatMessage(msg); });
  $("#command-form").addEventListener("submit",e=>{ e.preventDefault(); sendCommand($("#command-input").value); });
  $$(".pill-btn[data-cmd]").forEach(btn=>btn.addEventListener("click",()=>{ $("#command-input").value=btn.getAttribute("data-cmd"); sendCommand(btn.getAttribute("data-cmd")); }));
  $$("[data-quick-cmd]").forEach(btn=>btn.addEventListener("click",()=>sendCommand(btn.getAttribute("data-quick-cmd"))));

  $("#quick-open-form").addEventListener("submit",e=>{ e.preventDefault(); const app=$("#quick-app-name").value.trim(); if(app){ $("#quick-app-name").value=""; sendCommand(`Open ${app}`); } });
  $("#quick-brightness").addEventListener("input",e=>$("#quick-bright-val").textContent=`${e.target.value}%`);
  $("#quick-brightness").addEventListener("change",e=>sendCommand(`Set brightness to ${e.target.value}%`));
  $("#quick-volume").addEventListener("input",e=>$("#quick-vol-val").textContent=`${e.target.value}%`);
  $("#quick-volume").addEventListener("change",e=>sendCommand(`Set volume to ${e.target.value}%`));

  $("#quick-msg-form").addEventListener("submit",e=>{
    e.preventDefault();
    const kind=$("#quick-msg-type").value, to=$("#quick-msg-to").value.trim(), msg=$("#quick-msg-text").value.trim();
    let prompt="";
    if(kind==="call"){ if(!to) return showToast("Enter number"); prompt=`Call ${to}`; }
    else if(kind==="speak"){ if(!msg) return showToast("Enter text"); prompt=`Say ${msg}`; }
    else if(kind==="notify"){ if(!msg) return showToast("Enter message"); prompt=`Notify me ${msg}`; }
    else if(kind==="sms"){ if(!to||!msg) return showToast("Enter recipient and message"); prompt=`Send SMS to ${to} saying ${msg}`; }
    else { if(!to||!msg) return showToast("Enter recipient and message"); prompt=`Open WhatsApp and message ${to} that ${msg}`; }
    $("#quick-msg-text").value=""; sendCommand(prompt);
  });

  $("#quick-alarm-form").addEventListener("submit",e=>{ e.preventDefault(); sendCommand(`Set an alarm for ${$("#quick-alarm-time").value||"06:30"}`); });
  $("#quick-nav-form").addEventListener("submit",e=>{ e.preventDefault(); const q=$("#quick-nav-query").value.trim(); if(q){ $("#quick-nav-query").value=""; sendCommand(`Navigate to ${q}`); } });
  $("#btn-quick-yt").addEventListener("click",()=>{ const q=$("#quick-nav-query").value.trim(); if(q){ $("#quick-nav-query").value=""; sendCommand(`Play ${q} on YouTube`); } });

  $("#sched-type").addEventListener("change",e=>{ const d=e.target.value==="delay"; $("#sched-time").classList.toggle("hidden",d); $("#sched-minutes").classList.toggle("hidden",!d); });
  $("#schedule-form").addEventListener("submit",e=>{
    e.preventDefault();
    const type=$("#sched-type").value, action=$("#sched-prompt").value.trim();
    if(!action) return showToast("Enter an action");
    let prompt="";
    if(type==="delay") prompt=`In ${Math.max(1,Number($("#sched-minutes").value||5))} minutes ${action}`;
    else if(type==="weekday") prompt=`Every weekday at ${$("#sched-time").value||"08:30"} ${action}`;
    else prompt=`Every day at ${$("#sched-time").value||"08:30"} ${action}`;
    $("#sched-prompt").value=""; sendCommand(prompt);
  });

  $("#rule-trigger").addEventListener("change",e=>{
    const v=e.target.value, inp=$("#rule-cond-val");
    if(v==="battery") inp.placeholder="Threshold (e.g. 20)";
    else if(v==="wifi") inp.placeholder="Wi-Fi name (e.g. Office-5G)";
    else inp.placeholder="Sender name (e.g. Mom)";
  });
  $("#rule-form").addEventListener("submit",e=>{
    e.preventDefault();
    const trigger=$("#rule-trigger").value, cond=$("#rule-cond-val").value.trim(), action=$("#rule-action").value.trim();
    if(!action) return showToast("Enter action");
    let prompt="";
    if(trigger==="battery") prompt=`When battery drops below ${cond||"20"}%, ${action}`;
    else if(trigger==="wifi") prompt=`When Wi-Fi connects to ${cond||"Office-5G"}, ${action}`;
    else prompt=cond?`When I get a WhatsApp message from ${cond}, ${action}`:`When I get a WhatsApp message, ${action}`;
    $("#rule-action").value=""; sendCommand(prompt);
  });

  $("#recipe-select").addEventListener("change",previewRecipe);
  for(const verb of ["enable","disable"]) $(`#recipe-${verb}`).addEventListener("click",()=>{ const id=$("#recipe-select").value; if(id) sendCommand(`${verb} automation ${id}`); });

  $("#btn-refresh-memory").addEventListener("click",loadMemory);
  $("#memory-add-form").addEventListener("submit",async e=>{
    e.preventDefault();
    const content=$("#mem-content-input").value.trim();
    if(!content) return showToast("Enter content");
    try {
      await api("/api/memory/remember",{method:"POST",body:JSON.stringify({content,type:$("#mem-type-select").value,importance:7})});
      $("#mem-content-input").value=""; showToast("Memory saved"); loadMemory();
    } catch(err){ showToast(err.message); }
  });

  // Jarvis X: Goal form
  $("#goal-form")?.addEventListener("submit",async e=>{
    e.preventDefault();
    const value=$("#goal-input").value.trim();
    if(!value) return;
    try {
      await api("/api/goals",{method:"POST",body:JSON.stringify({title:value,deviceId:state.selectedDeviceId})});
      $("#goal-input").value=""; showToast("Goal added"); refreshAgentPage();
    } catch(err){ showToast(err.message); }
  });

  $("#agent-run-form").addEventListener("submit",e=>{ e.preventDefault(); const goal=$("#agent-goal-input").value.trim(); if(goal) runAgent(goal); });
  $("#btn-refresh-models").addEventListener("click",loadModels);

  $("#btn-copy-inline-token")?.addEventListener("click",()=>copyText($("#inline-token").textContent,"Token"));
  $("#btn-copy-origin")?.addEventListener("click",()=>copyText($("#connect-origin").textContent,"URL"));
  $("#btn-copy-token")?.addEventListener("click",()=>copyText($("#connect-token").textContent,"Token"));

  $("#safety-toggle").addEventListener("change",async e=>{
    await api("/api/settings",{method:"POST",body:JSON.stringify({confirm_sensitive_actions:e.target.checked})});
    showToast("Safety saved"); refreshState();
  });
  $("#device-selector").addEventListener("change",e=>{ state.selectedDeviceId=e.target.value; renderDeviceUI(); });

  $("#settings-form").addEventListener("submit",async e=>{
    e.preventDefault();
    await api("/api/settings",{method:"POST",body:JSON.stringify({
      timezone:$("#set-timezone").value.trim()||"Asia/Kolkata",
      llm_config:{enabled:$("#set-llm-enabled").checked,baseUrl:$("#set-llm-url").value.trim(),model:$("#set-llm-model").value.trim(),apiKey:$("#set-llm-key").value.trim()}
    })});
    showToast("Settings saved"); refreshState();
  });
  const populate=setInterval(()=>{ const s=state.data?.settings; if(!s) return;
    $("#set-timezone").value=s.timezone||"Asia/Kolkata";
    $("#set-llm-enabled").checked=!!s.llm_config?.enabled;
    $("#set-llm-url").value=s.llm_config?.baseUrl||"https://api.openai.com/v1/chat/completions";
    $("#set-llm-model").value=s.llm_config?.model||"gpt-4o-mini";
    $("#set-llm-key").value=s.llm_config?.apiKey||"";
    clearInterval(populate);
  },300);

  document.addEventListener("click",async e=>{
    const goto=e.target.getAttribute("data-goto"); if(goto) return switchPage(goto);
    const approve=e.target.getAttribute("data-approve");
    if(approve){ await api(`/api/commands/${encodeURIComponent(approve)}/approve`,{method:"POST"}); showToast("Approved"); return refreshState(); }
    const cancel=e.target.getAttribute("data-cancel");
    if(cancel){ await api(`/api/commands/${encodeURIComponent(cancel)}/cancel`,{method:"POST"}); showToast("Cancelled"); return refreshState(); }
    const tt=e.target.getAttribute("data-toggle-task");
    if(tt){ await api(`/api/tasks/${encodeURIComponent(tt)}/toggle`,{method:"POST"}); return refreshState(); }
    const dt=e.target.getAttribute("data-delete-task");
    if(dt){ await api(`/api/tasks/${encodeURIComponent(dt)}`,{method:"DELETE"}); return refreshState(); }
    const tr=e.target.getAttribute("data-toggle-rule");
    if(tr){ await api(`/api/rules/${encodeURIComponent(tr)}/toggle`,{method:"POST"}); return refreshState(); }
    const dr=e.target.getAttribute("data-delete-rule");
    if(dr){ await api(`/api/rules/${encodeURIComponent(dr)}`,{method:"DELETE"}); return refreshState(); }
    const dm=e.target.getAttribute("data-del-mem");
    if(dm){ try{ await api(`/api/memory/delete?id=${encodeURIComponent(dm)}`,{method:"DELETE"}); showToast("Memory deleted"); loadMemory(); }catch(err){ showToast(err.message); } }
    const forgetId=e.target.getAttribute("data-forget");
    if(forgetId){ try{ await api("/api/memory",{method:"DELETE",body:JSON.stringify({id:forgetId})}); showToast("Forgotten"); refreshAgentPage(); }catch(err){ showToast(err.message); } }
  });

  $("#btn-sim-whatsapp").addEventListener("click",async()=>{ await api("/api/notifications",{method:"POST",body:JSON.stringify({deviceId:"sim-pixel-9",fromSimulator:true,app:"WhatsApp",sender:"Mom",text:"Beta, have you reached?"})}); showToast("Simulated WhatsApp"); refreshState(); });
  $("#btn-sim-low-bat").addEventListener("click",async()=>{ await api("/api/devices/sim-pixel-9/telemetry",{method:"POST",body:JSON.stringify({battery:15})}); showToast("Battery 15%"); refreshState(); });
  $("#btn-sim-wifi").addEventListener("click",async()=>{ await api("/api/devices/sim-pixel-9/telemetry",{method:"POST",body:JSON.stringify({wifi:"Office-5G"})}); showToast("Wi-Fi Office-5G"); refreshState(); });
  $("#btn-sim-toggle-lock").addEventListener("click",async()=>{ const sim=(state.data?.devices||[]).find(d=>d.id==="sim-pixel-9"); const next=!sim?.telemetry?.locked; await api("/api/devices/sim-pixel-9/telemetry",{method:"POST",body:JSON.stringify({locked:next})}); showToast(next?"Locked":"Unlocked"); refreshState(); });

  const SR=window.SpeechRecognition||window.webkitSpeechRecognition, micBtn=$("#btn-mic");
  if(SR){ const rec=new SR(); rec.lang="en-US"; rec.interimResults=false;
    micBtn.addEventListener("click",()=>{ micBtn.classList.add("listening"); rec.start(); });
    rec.onresult=ev=>{ const t=ev.results?.[0]?.[0]?.transcript||""; $("#command-input").value=t; micBtn.classList.remove("listening"); if(t) sendCommand(t); };
    rec.onerror=()=>micBtn.classList.remove("listening");
    rec.onend=()=>micBtn.classList.remove("listening");
  } else micBtn.title="Speech API unavailable";
}

applySavedTheme();
setupListeners();
$("#operator-login").onsubmit=e=>{ e.preventDefault(); operatorToken=e.target.elements.secret.value; e.target.reset(); refreshState(); };
refreshState();
setInterval(refreshState,3000);
