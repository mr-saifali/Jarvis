/* ═══════════════════════════════════════════════════════
   J.A.R.V.I.S. — Complete HUD Application
═══════════════════════════════════════════════════════ */
const DEFAULT_APK_URL = "https://github.com/mr-saifali/Jarvis/releases/download/latest/jarvis-agent.apk";
const state = { data: null, selectedDeviceId: "auto", activePage: "chat", toastTimer: null, chatHistory: [], cmdIndex: -1 };
const chatState = { sessionId: null };
let appStarted = false; // Prevent double-start / race condition
const $ = (s) => document.querySelector(s);
const $$ = (s) => Array.from(document.querySelectorAll(s));
function esc(s) { return String(s ?? "").replace(/&/g,"&amp;").replace(/</g,"&lt;").replace(/>/g,"&gt;").replace(/"/g,"&quot;"); }
function fmtTime(iso) { if (!iso) return "--:--"; const d = new Date(iso); return isNaN(d) ? "--:--" : d.toLocaleTimeString([], {hour:"2-digit",minute:"2-digit"}); }

let operatorToken = "";
async function api(path, options = {}) {
  const res = await fetch(path, { ...options, headers: { "Content-Type":"application/json", Authorization:`Bearer ${operatorToken}`, ...(options.headers||{}) } });
  const json = await res.json().catch(() => ({}));
  if (!res.ok || json.ok === false) throw new Error(json.error || `Request failed (${res.status})`);
  return json;
}

function showToast(msg) {
  const el = $("#toast"); if (!el) return;
  el.textContent = msg; el.classList.add("show");
  clearTimeout(state.toastTimer);
  state.toastTimer = setTimeout(() => el.classList.remove("show"), 3000);
}
function copyText(text, label) {
  if (!navigator.clipboard) { showToast(text); return; }
  navigator.clipboard.writeText(text).then(() => showToast(`${label} copied`), () => showToast(text));
}

/* ═══ BOOT SEQUENCE ═══ */
function runBootSequence() {
  const overlay = $("#boot-overlay");
  if (overlay) overlay.classList.remove("hidden");
  const status = $("#boot-status");
  const fill = $("#boot-fill");
  const log = $("#boot-log");
  const steps = [
    { pct: 10, msg: "Initializing neural core...", log: "> core.init() OK" },
    { pct: 25, msg: "Loading memory engine...", log: "> memory.engine: 12 tables loaded" },
    { pct: 40, msg: "Connecting to Supabase...", log: "> supabase: connected (pgvector)" },
    { pct: 55, msg: "Calibrating model router...", log: "> router: anthropic, openai, gemini" },
    { pct: 70, msg: "Loading agent tools...", log: "> agent: 15 tools registered" },
    { pct: 85, msg: "Safety guardrails active...", log: "> safety: 3-level audit enabled" },
    { pct: 95, msg: "Rendering HUD...", log: "> ui: 10 pages mounted" },
    { pct: 100, msg: "All systems operational.", log: "> status: READY" },
  ];
  let i = 0;
  const tick = () => {
    try {
      if (i >= steps.length) {
        setTimeout(() => {
          try {
            overlay.classList.add("done");
            $("#app").classList.remove("hidden");
            const ac = $("#auth-container"); if (ac) ac.classList.add("hidden");
            initApp();
          } catch (e) {
            console.error("Boot finish error:", e);
            overlay.classList.add("done");
            $("#app").classList.remove("hidden");
            const ac = $("#auth-container"); if (ac) ac.classList.add("hidden");
          }
        }, 400);
        return;
      }
      const s = steps[i++];
      if (fill) fill.style.width = s.pct + "%";
      if (status) status.textContent = s.msg;
      if (log) { log.innerHTML += `<div>${esc(s.log)}</div>`; log.scrollTop = log.scrollHeight; }
      setTimeout(tick, 280 + Math.random() * 200);
    } catch (e) {
      console.error("Boot tick error:", e);
      overlay.classList.add("done");
      $("#app").classList.remove("hidden");
      const ac = $("#auth-container"); if (ac) ac.classList.add("hidden");
      try { initApp(); } catch (e2) { console.error(e2); }
    }
  };
  setTimeout(tick, 600);
}

/* ═══ PARTICLE CANVAS ═══ */
function initParticles() {
  const canvas = $("#particle-canvas");
  if (!canvas || window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
  const ctx = canvas.getContext("2d");
  let w, h, particles = [];
  function resize() { w = canvas.width = window.innerWidth; h = canvas.height = window.innerHeight; }
  resize();
  window.addEventListener("resize", resize);
  for (let i = 0; i < 50; i++) {
    particles.push({ x: Math.random() * w, y: Math.random() * h, r: Math.random() * 1.5 + 0.5, vx: (Math.random() - 0.5) * 0.3, vy: (Math.random() - 0.5) * 0.3, a: Math.random() * 0.3 + 0.1 });
  }
  function draw() {
    ctx.clearRect(0, 0, w, h);
    particles.forEach(p => {
      p.x += p.vx; p.y += p.vy;
      if (p.x < 0) p.x = w; if (p.x > w) p.x = 0;
      if (p.y < 0) p.y = h; if (p.y > h) p.y = 0;
      ctx.beginPath();
      ctx.arc(p.x, p.y, p.r, 0, Math.PI * 2);
      ctx.fillStyle = `rgba(34, 211, 238, ${p.a})`;
      ctx.fill();
    });
    // Draw connections
    for (let i = 0; i < particles.length; i++) {
      for (let j = i + 1; j < particles.length; j++) {
        const dx = particles[i].x - particles[j].x;
        const dy = particles[i].y - particles[j].y;
        const dist = Math.sqrt(dx * dx + dy * dy);
        if (dist < 120) {
          ctx.beginPath();
          ctx.moveTo(particles[i].x, particles[i].y);
          ctx.lineTo(particles[j].x, particles[j].y);
          ctx.strokeStyle = `rgba(34, 211, 238, ${0.06 * (1 - dist / 120)})`;
          ctx.lineWidth = 0.5;
          ctx.stroke();
        }
      }
    }
    requestAnimationFrame(draw);
  }
  draw();
}

/* ═══ COMMAND PALETTE ═══ */
const COMMANDS = [
  { icon: "🏠", label: "Dashboard", hint: "Home", action: () => switchPage("home") },
  { icon: "💬", label: "AI Chat", hint: "C", action: () => switchPage("chat") },
  { icon: "📱", label: "Phone Control", hint: "P", action: () => switchPage("control") },
  { icon: "🧠", label: "Memory", hint: "M", action: () => switchPage("memory") },
  { icon: "⚡", label: "Agent Console", hint: "A", action: () => switchPage("agent") },
  { icon: "🔬", label: "Model Router", hint: "", action: () => switchPage("models") },
  { icon: "⏰", label: "Schedules", hint: "S", action: () => switchPage("schedules") },
  { icon: "🔄", label: "Automations", hint: "", action: () => switchPage("rules") },
  { icon: "📝", label: "Vault", hint: "", action: () => switchPage("vault") },
  { icon: "🔗", label: "Connect Phone", hint: "", action: () => switchPage("connect") },
  { icon: "⚙️", label: "Settings", hint: "", action: () => switchPage("settings") },
  { icon: "🔦", label: "Torch On", hint: "cmd", action: () => sendCommand("Turn on flashlight") },
  { icon: "💡", label: "Torch Off", hint: "cmd", action: () => sendCommand("Turn off flashlight") },
  { icon: "📷", label: "Screenshot", hint: "cmd", action: () => sendCommand("Take a screenshot") },
  { icon: "🔔", label: "Ring Phone", hint: "cmd", action: () => sendCommand("Ring my phone") },
  { icon: "🔇", label: "DND On", hint: "cmd", action: () => sendCommand("Turn on Do Not Disturb") },
  { icon: "📋", label: "Briefing", hint: "cmd", action: () => sendCommand("Aaj ki briefing") },
  { icon: "🗣", label: "Speak Test", hint: "cmd", action: () => sendCommand("Say At your service sir") },
];

function openCmdPalette() {
  $("#cmd-palette").classList.remove("hidden");
  $("#cmd-input").value = "";
  $("#cmd-input").focus();
  renderCmdResults("");
}
function closeCmdPalette() { $("#cmd-palette").classList.add("hidden"); state.cmdIndex = -1; }

function renderCmdResults(query) {
  const q = query.toLowerCase().trim();
  const filtered = q ? COMMANDS.filter(c => c.label.toLowerCase().includes(q) || c.hint.toLowerCase().includes(q)) : COMMANDS;
  state.cmdIndex = -1;
  $("#cmd-results").innerHTML = filtered.map((c, i) =>
    `<button class="cmd-item" data-cmd-idx="${COMMANDS.indexOf(c)}"><span class="cmd-item-icon">${c.icon}</span><span class="cmd-item-label">${esc(c.label)}</span>${c.hint ? `<span class="cmd-item-hint">${esc(c.hint)}</span>` : ""}</button>`
  ).join("") || `<div class="activity-empty">No results</div>`;

  $$(".cmd-item").forEach(btn => btn.addEventListener("click", () => {
    const cmd = COMMANDS[parseInt(btn.getAttribute("data-cmd-idx"))];
    closeCmdPalette();
    cmd.action();
  }));
}

/* ═══ CLOCK ═══ */
function updateClock() {
  const now = new Date();
  const time = now.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  const el = $("#hud-clock"); if (el) el.textContent = time;
  const ht = $("#home-time"); if (ht) ht.textContent = time;
  const g = $("#home-greeting");
  if (g) {
    const h = now.getHours();
    g.textContent = h < 12 ? "Good morning" : h < 17 ? "Good afternoon" : h < 21 ? "Good evening" : "Working late";
  }
}

/* ═══ DEVICE HELPERS ═══ */
function getRealDevices() { return (state.data?.devices || []).filter(d => d.type !== "simulator"); }
function getSelectedDevice() {
  const devices = state.data?.devices || [];
  if (state.selectedDeviceId && state.selectedDeviceId !== "auto") { const e = devices.find(d => d.id === state.selectedDeviceId); if (e) return e; }
  return devices.find(d => d.type !== "simulator" && d.online) || devices.find(d => d.type !== "simulator") || devices[0] || null;
}
function syncApkLinks() { const u = state.data?.apkUrl || DEFAULT_APK_URL; $$(".apk-download-link").forEach(a => a.setAttribute("href", u)); }

/* ═══ HOME DASHBOARD ═══ */
function renderHome() {
  if (!state.data) return;
  const active = getSelectedDevice();
  const tel = active?.telemetry || {};
  const real = getRealDevices();

  // Device widget
  const wStatus = $("#w-device-status");
  if (wStatus) {
    wStatus.textContent = active ? (active.online ? "Online" : "Offline") : "None";
    wStatus.className = "widget-badge " + (active?.online ? "online" : "");
  }
  const radarDot = $("#radar-dot");
  if (radarDot) radarDot.className = "radar-dot" + (active?.online ? "" : " offline");

  const setVal = (id, v) => { const el = $(id); if (el) el.textContent = v; };
  setVal("#w-battery", typeof tel.battery === "number" ? `${tel.battery}%` : "--%");
  setVal("#w-volume", typeof tel.volume === "number" ? `${tel.volume}%` : "--%");
  setVal("#w-brightness", typeof tel.brightness === "number" ? `${tel.brightness}%` : "--%");
  setVal("#w-dnd", tel.dnd ? "On" : "Off");

  // System widget
  const memCount = (state.data?.memories || []).length;
  const cmdCount = (state.data?.commands || []).length;
  const modelCount = state.data?.llmProviders?.length || 0;
  setVal("#w-memory", memCount);
  setVal("#w-commands", cmdCount);
  setVal("#w-models", modelCount || "--");
  const setBar = (id, pct) => { const el = $(id); if (el) el.style.width = Math.min(100, pct) + "%"; };
  setBar("#w-memory-bar", memCount * 4);
  setBar("#w-commands-bar", cmdCount * 5);
  setBar("#w-models-bar", modelCount * 25);

  // Recent activity
  const activityEl = $("#home-activity");
  if (activityEl) {
    const cmds = (state.data?.commands || []).slice(0, 5);
    activityEl.innerHTML = cmds.length === 0
      ? `<div class="activity-empty">No activity yet</div>`
      : cmds.map(c => `<div class="activity-item"><span class="act-icon">${c.status === "completed" ? "✅" : c.status === "awaiting_approval" ? "⏳" : "📋"}</span><span class="act-text">${esc(c.prompt)}</span><span class="act-time">${fmtTime(c.created_at)}</span></div>`).join("");
  }

  // Model mini list
  const modelsEl = $("#home-models");
  if (modelsEl) {
    const providers = state.data?.llmProviders || [];
    modelsEl.innerHTML = providers.length === 0
      ? `<div class="activity-empty">No providers configured</div>`
      : providers.map(p => {
          const info = { anthropic: ["🧠", "Claude Opus"], openai: ["⚡", "GPT-4o"], gemini: ["🔮", "Gemini"], openrouter: ["🌐", "OpenRouter"], fable: ["✨", "Fable"] }[p] || ["🤖", p];
          return `<div class="model-mini"><span class="mm-icon">${info[0]}</span><span class="mm-name">${info[1]}</span><span class="mm-status ok">Active</span></div>`;
        }).join("");
  }
}

/* ═══ RENDER: Commands ═══ */
function renderCommands() {
  const cmds = state.data?.commands || [];
  const el = $("#count-cmds"); if (el) el.textContent = cmds.length;
  const list = $("#commands-list"); if (!list) return;
  if (!cmds.length) { list.innerHTML = `<div class="activity-empty">No commands yet.</div>`; return; }
  list.innerHTML = cmds.map(cmd => {
    const steps = (cmd.actions || []).map(a => `<span class="step-pill">${esc(a.label || a.type)} (${esc(a.status || cmd.status)})</span>`).join("");
    const approvals = cmd.status === "awaiting_approval" ? `<div class="row-actions"><button class="btn btn-sm btn-success" data-approve="${esc(cmd.id)}">Approve</button><button class="btn btn-sm btn-danger" data-cancel="${esc(cmd.id)}">Cancel</button></div>` : "";
    return `<div class="cmd-hist-item"><div class="cmd-hist-top"><div><div class="cmd-hist-prompt">${esc(cmd.prompt)}</div><div class="cmd-hist-meta">${esc(cmd.device_name || cmd.device_id)} · ${fmtTime(cmd.created_at)} · ${esc(cmd.result_message || "")}</div></div><span class="badge badge-${esc(cmd.status)}">${esc(cmd.status.replace("_", " "))}</span></div>${steps ? `<div class="step-pills">${steps}</div>` : ""}${approvals}</div>`;
  }).join("");
}

/* ═══ RENDER: Tasks ═══ */
function renderTasks() {
  const tasks = state.data?.tasks || [];
  const el = $("#count-tasks"); if (el) el.textContent = tasks.length;
  const list = $("#tasks-list"); if (!list) return;
  if (!tasks.length) { list.innerHTML = `<div class="activity-empty">No schedules yet.</div>`; return; }
  list.innerHTML = tasks.map(t => {
    const sched = t.schedule_type === "cron" ? `Cron: ${t.cron_expr}` : t.schedule_type === "interval" ? `Every ${t.interval_seconds}s` : `Once at ${fmtTime(t.run_at)}`;
    return `<div class="list-card"><div class="list-card-top"><div><div class="list-card-title">${esc(t.name)}</div><div class="list-card-sub">${esc(sched)} · Runs: ${t.run_count || 0}</div></div><span class="badge ${t.enabled ? "badge-completed" : "badge-cancelled"}">${t.enabled ? "active" : "paused"}</span></div><div class="row-actions"><button class="btn btn-sm btn-outline" data-toggle-task="${esc(t.id)}">${t.enabled ? "Pause" : "Resume"}</button><button class="btn btn-sm btn-danger" data-delete-task="${esc(t.id)}">Delete</button></div></div>`;
  }).join("");
}

/* ═══ RENDER: Rules ═══ */
function renderRules() {
  const recipes = state.data?.automationCatalog || [];
  const sel = $("#recipe-select");
  if (sel && sel.options.length !== recipes.length) sel.replaceChildren(...recipes.map(r => new Option(`${r.category} · ${r.name}`, r.id)));
  const preview = $("#recipe-preview");
  if (preview) preview.textContent = recipes.find(r => r.id === sel?.value)?.description || "";

  const rules = state.data?.rules || [];
  const el = $("#count-rules"); if (el) el.textContent = rules.length;
  const list = $("#rules-list"); if (!list) return;
  if (!rules.length) { list.innerHTML = `<div class="activity-empty">No automation rules yet.</div>`; return; }
  list.innerHTML = rules.map(r => `<div class="list-card"><div class="list-card-top"><div><div class="list-card-title">${esc(r.name)}</div><div class="list-card-sub">${esc(r.event_type)} · ${esc(JSON.stringify(r.condition))} · Hits: ${r.hit_count || 0}</div></div><span class="badge ${r.enabled ? "badge-completed" : "badge-cancelled"}">${r.enabled ? "active" : "paused"}</span></div><div class="row-actions"><button class="btn btn-sm btn-outline" data-toggle-rule="${esc(r.id)}">${r.enabled ? "Pause" : "Resume"}</button><button class="btn btn-sm btn-danger" data-delete-rule="${esc(r.id)}">Delete</button></div></div>`).join("");
}

/* ═══ RENDER: Vault ═══ */
function renderVault() {
  const vault = state.data?.vault || [];
  const el = $("#count-vault"); if (el) el.textContent = vault.length;
  const list = $("#vault-list"); if (!list) return;
  if (!vault.length) { list.innerHTML = `<div class="activity-empty">No saved notes yet.</div>`; return; }
  list.innerHTML = vault.map(v => `<div class="list-card"><div class="list-card-top"><div><div class="list-card-title">${esc(v.title)}</div><div class="list-card-sub">${esc(v.destination)} · ${fmtTime(v.created_at)}</div></div><span class="badge badge-completed">${esc(v.destination)}</span></div><div class="list-card-content">${esc(v.content)}</div></div>`).join("");
}

/* ═══ RENDER: Logs ═══ */
function renderLogs() {
  const logs = state.data?.logs || [];
  const el = $("#logs-list"); if (!el) return;
  el.innerHTML = logs.length === 0 ? `<div class="activity-empty">No logs yet.</div>` : logs.map(l => `<div class="log-line"><span class="log-time">${fmtTime(l.created_at)}</span><span class="log-src">[${esc(l.source)}]</span><span class="log-${esc(l.level)}">${esc(l.message)}</span></div>`).join("");
}

/* ═══ RENDER: All ═══ */
function renderAll() {
  if (!state.data) return;
  syncApkLinks();
  // Header info
  const s = state.data?.settings;
  if (s) {
    const toggle = $("#safety-toggle"); if (toggle) toggle.checked = !!s.confirm_sensitive_actions;
    const origin = window.location.origin;
    const o1 = $("#inline-origin"); if (o1) o1.textContent = origin;
    const o2 = $("#connect-origin"); if (o2) o2.textContent = origin;
    const t1 = $("#connect-token"); if (t1) t1.textContent = "<your device token>";
  }
  // HUD status
  const conn = $("#hud-conn"); const dot = $("#hud-dot");
  if (conn) conn.textContent = "Online";
  if (dot) { dot.className = "hud-dot online"; }
  const active = getSelectedDevice();
  const hd = $("#hud-device");
  if (hd) hd.textContent = active ? (active.type === "simulator" ? "Test Phone" : active.name || "Android") : "--";

  renderHome();
  renderCommands();
  renderTasks();
  renderRules();
  renderVault();
  renderLogs();
  renderDeviceControl();
}

function renderDeviceControl() {
  const active = getSelectedDevice();
  const hasReal = getRealDevices().length > 0;
  const banner = $("#setup-banner");
  if (banner) banner.style.display = hasReal ? "none" : "";
  const pill = $("#ctrl-status");
  if (pill && active) {
    const isReal = active.type !== "simulator";
    pill.textContent = active.online ? (isReal ? "Phone Online" : "Test Mode") : "Offline";
    pill.className = "status-pill " + (active.online && isReal ? "online" : "offline");
  }
  // Update sliders from telemetry
  const tel = active?.telemetry || {};
  if (typeof tel.brightness === "number") {
    const s = $("#quick-brightness"); if (s) s.value = tel.brightness;
    const v = $("#quick-bright-val"); if (v) v.textContent = `${tel.brightness}%`;
  }
  if (typeof tel.volume === "number") {
    const s = $("#quick-volume"); if (s) s.value = tel.volume;
    const v = $("#quick-vol-val"); if (v) v.textContent = `${tel.volume}%`;
  }
}

async function refreshState() {
  try {
    state.data = await api("/api/state");
    renderAll();
  } catch (err) {
    // Supabase might be unreachable — don't crash, just show offline
    const conn = $("#hud-conn"); const dot = $("#hud-dot");
    if (conn) conn.textContent = "Degraded";
    if (dot) dot.className = "hud-dot offline";
    console.warn("State refresh failed:", err.message);
    // Still render whatever we have
    if (state.data) renderAll();
  }
}

/* ═══ COMMAND ═══ */
async function sendCommand(prompt) {
  const trimmed = prompt.trim(); if (!trimmed) return;
  try {
    const res = await api("/api/command", { method: "POST", body: JSON.stringify({ prompt: trimmed, deviceId: state.selectedDeviceId }) });
    const resp = $("#command-response");
    if (resp) resp.textContent = res.summary || "Sent to Jarvis";
    showToast(res.kind === "briefing" ? "Briefing ready" : res.summary || "Sent to Jarvis");
    const ci = $("#command-input"); if (ci) ci.value = "";
    await refreshState();
  } catch (err) { showToast(`Error: ${err.message}`); }
}

/* ═══ PAGE SWITCHING ═══ */
function switchPage(page) {
  state.activePage = page;
  $$(".hud-nav-btn").forEach(b => b.classList.toggle("active", b.getAttribute("data-page") === page));
  $$(".page").forEach(p => p.classList.toggle("active", p.id === `page-${page}`));
  // Close more menu
  const mm = $("#more-menu"); if (mm) mm.classList.add("hidden");
  // Load page data on demand
  try {
    if (page === "memory") loadMemory();
    if (page === "agent") loadAgent();
    if (page === "models") loadModels();
    if (page === "home") renderHome();
    if (page === "chat") { const ci = $("#chat-input"); if (ci) ci.focus(); }
  } catch (e) { console.warn("Page load:", e); }
}

/* ═══ AI CHAT ═══ */
function addChatMessage(role, content, meta = "") {
  const empty = $("#chat-empty"); if (empty) empty.remove();
  const div = document.createElement("div");
  div.className = `chat-msg ${role}`;
  div.innerHTML = `<div class="chat-avatar">${role === "ai" ? "J" : "U"}</div><div><div class="chat-bubble">${esc(content)}</div>${meta ? `<div class="chat-meta">${esc(meta)}</div>` : ""}</div>`;
  const body = $("#chat-messages");
  body.appendChild(div);
  body.scrollTop = body.scrollHeight;
  return div;
}

async function sendChatMessage(message) {
  if (!message.trim()) return;
  state.chatHistory.push({ role: "user", content: message });
  addChatMessage("user", message);
  const typingDiv = document.createElement("div");
  typingDiv.className = "chat-msg ai"; typingDiv.id = "chat-typing";
  typingDiv.innerHTML = `<div class="chat-avatar">J</div><div><div class="chat-bubble"><div class="typing-indicator"><span></span><span></span><span></span></div></div></div>`;
  const body = $("#chat-messages");
  body.appendChild(typingDiv);
  body.scrollTop = body.scrollHeight;
  try {
    // Jarvis X session chat (multi-turn + memory)
    const res = await fetch("/api/chat/session", {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${operatorToken}` },
      body: JSON.stringify({ sessionId: chatState.sessionId, message })
    });
    const data = await res.json();
    const t = $("#chat-typing"); if (t) t.remove();
    if (data.ok) {
      chatState.sessionId = data.sessionId || chatState.sessionId;
      const meta = data.modelUsed ? "Jarvis X" : "Deterministic";
      addChatMessage("ai", data.reply || data.content || "No response", meta);
      state.chatHistory.push({ role: "assistant", content: data.reply || data.content });
    } else addChatMessage("ai", `Error: ${data.error || "Unknown error"}`);
  } catch (err) {
    const t = $("#chat-typing"); if (t) t.remove();
    addChatMessage("ai", `Connection error: ${err.message}`);
  }
}

/* ═══ MEMORY ═══ */
async function loadMemory() {
  try {
    const stats = await api("/api/memory/stats");
    const s = stats.stats || {};
    const set = (id, v) => { const el = $(id); if (el) el.textContent = v; };
    set("#mem-total", s.total || 0);
    set("#mem-facts", s.byType?.fact || 0);
    set("#mem-prefs", s.byType?.preference || 0);
    set("#mem-avg-imp", (s.avgImportance || 0).toFixed(1));
    const cm = $("#count-memory"); if (cm) cm.textContent = s.total || 0;

    const recall = await api("/api/memory/recall", { method: "POST", body: JSON.stringify({ query: "", limit: 50, minImportance: 1, includeConversations: true }) });
    const memories = recall.memories || [];
    const grid = $("#memory-grid");
    if (!grid) return;
    if (!memories.length) { grid.innerHTML = `<div class="activity-empty">No memories yet. Add one above or chat with Jarvis!</div>`; return; }
    grid.innerHTML = memories.map(m => {
      const impDots = Array.from({ length: 10 }, (_, i) => `<span class="imp-dot ${i < (m.importance || 5) ? "filled" : ""}"></span>`).join("");
      return `<div class="mem-card"><button class="mem-delete" data-del-mem="${esc(m.id)}" title="Delete" aria-label="Delete">&times;</button><div class="mem-type">${esc(m.type)}</div><div class="mem-content">${esc(m.content)}</div><div class="mem-meta"><div class="mem-importance">${impDots}</div><span>${fmtTime(m.created_at)}</span></div></div>`;
    }).join("");
  } catch (err) { const g = $("#memory-grid"); if (g) g.innerHTML = `<div class="activity-empty">Error: ${esc(err.message)}</div>`; }
}

/* ═══ AGENT ═══ */
async function loadAgent() {
  try {
    const tools = await api("/api/agent/tools");
    const tc = $("#agent-tools-count"); if (tc) tc.textContent = tools.total || 0;
    const tcnt = $("#tool-count"); if (tcnt) tcnt.textContent = tools.total || 0;
    const tg = $("#tool-grid");
    if (tg) tg.innerHTML = (tools.tools || []).map(t => `<div class="tool-chip ${t.sensitive ? "sensitive" : ""}"><span>${esc(t.name)}</span><span class="cat">${esc(t.category)}</span></div>`).join("");

    const safety = await api("/api/agent/safety");
    const stats = safety.stats || {};
    const sl = $("#agent-safety-level"); if (sl) sl.textContent = "Active";
    const ac = $("#agent-audit-count"); if (ac) ac.textContent = stats.totalAudited || 0;
    const bc = $("#agent-blocked-count"); if (bc) bc.textContent = stats.byLevel?.blocked || 0;
    const al = $("#agent-audit-log");
    if (al) {
      const auditLog = safety.auditLog || [];
      al.innerHTML = auditLog.length === 0 ? `<div class="activity-empty">No entries.</div>` : auditLog.map(a => `<div class="log-line"><span class="log-time">${fmtTime(a.timestamp)}</span><span class="log-src">[${esc(a.safetyLevel)}]</span><span>${esc(a.action)}: ${esc((a.prompt || "").slice(0, 60))}</span></div>`).join("");
    }
    await refreshAgentPage();
  } catch (err) { const tg = $("#tool-grid"); if (tg) tg.innerHTML = `<div class="activity-empty">Error: ${esc(err.message)}</div>`; }
}

async function refreshAgentPage() {
  try {
    const [goals, skills, traces] = await Promise.all([
      api("/api/goals").catch(() => ({ goals: [] })),
      api("/api/skills").catch(() => ({ skills: [] })),
      api("/api/traces").catch(() => ({ traces: [] }))
    ]);
    const gl = $("#goals-list");
    if (gl) gl.innerHTML = (goals.goals || []).map(g => `<div class="doc-item"><div><strong>${esc(g.title)}</strong> · ${esc(g.status)}<br><span class="helper-text">${(g.milestones || []).map(m => esc(m.title)).join(" → ")}</span></div></div>`).join("") || `<div class="activity-empty">No goals yet.</div>`;
    const sl = $("#skills-list");
    if (sl) sl.innerHTML = (skills.skills || []).map(s => `<div class="doc-item"><div><strong>${esc(s.name)}</strong> <span class="helper-text">${esc(s.kind)} · ${esc(s.risk)}</span><br><span class="helper-text">${esc(s.description)}</span></div></div>`).join("") || `<div class="activity-empty">No skills registered.</div>`;
    const tl = $("#traces-list");
    if (tl) tl.innerHTML = (traces.traces || []).slice(0, 8).map(t => `<div class="log-line"><span class="log-src">[${esc(t.route)}/${esc(t.task)}]</span><span>${esc(t.model || "no-model")} · ${t.input_tokens}in/${t.output_tokens}out · $${t.cost_usd}${t.error ? " · " + esc(t.error) : ""}</span></div>`).join("") || `<div class="activity-empty">No model calls yet.</div>`;
  } catch (err) { console.error("Agent refresh failed:", err); }
}

async function runAgent(goal) {
  const output = $("#terminal-output");
  if (!output) return;
  const addLine = (text, cls = "") => {
    const line = document.createElement("div");
    line.className = `term-line ${cls}`;
    line.innerHTML = text;
    output.appendChild(line);
    output.scrollTop = output.scrollHeight;
  };
  addLine(`<span class="term-prompt">$</span> <span class="term-cmd">agent --execute "${esc(goal)}"</span>`);
  addLine(`<span class="term-output">Thinking...</span>`);
  try {
    const res = await api("/api/agent/execute", { method: "POST", body: JSON.stringify({ goal, deviceId: state.selectedDeviceId }) });
    (res.steps || []).forEach(s => {
      if (s.type === "thought") addLine(`<span class="term-output thought">💭 ${esc(s.content || "").slice(0, 120)}</span>`);
      if (s.type === "action") addLine(`<span class="term-output">⚡ ${esc(s.tool)}(${esc(JSON.stringify(s.params || {})).slice(0, 80)})</span>`);
      if (s.type === "observation") addLine(`<span class="term-output">👁 ${esc(s.content || "").slice(0, 100)}</span>`);
      if (s.type === "final") addLine(`<span class="term-output success">✅ ${esc(s.content || "")}</span>`);
    });
    addLine(`<span class="term-output ${res.success ? "success" : "error"}">${res.success ? "✓" : "✗"} ${esc(res.result || "Done")} (tokens: ${res.tokensUsed || 0}, steps: ${(res.steps || []).length})</span>`);
  } catch (err) {
    addLine(`<span class="term-output error">✗ Error: ${esc(err.message)}</span>`);
  }
}

/* ═══ MODELS ═══ */
const PROVIDER_INFO = {
  anthropic: { name: "Anthropic", model: "Claude Opus", role: "Heavy reasoning & planning", icon: "🧠" },
  openai: { name: "OpenAI", model: "GPT-4o", role: "Fast tasks, vision & TTS", icon: "⚡" },
  gemini: { name: "Google", model: "Gemini Flash", role: "Speed & fallback", icon: "🔮" },
  openrouter: { name: "OpenRouter", model: "Multi-model", role: "Fallback gateway", icon: "🌐" },
  fable: { name: "Fable", model: "Custom", role: "Custom model", icon: "✨" }
};

async function loadModels() {
  try {
    const status = await api("/api/llm/status");
    const providers = status.providers || [];
    const grid = $("#model-provider-grid");
    if (grid) {
      if (!providers.length) grid.innerHTML = `<div class="activity-empty">No LLM providers configured. Set API keys in .env.</div>`;
      else grid.innerHTML = providers.map(p => {
        const info = PROVIDER_INFO[p] || { name: p, model: "--", role: "Provider", icon: "🤖" };
        const circuit = status.circuits?.[p];
        const isDown = circuit?.open;
        return `<div class="model-card ${!isDown ? "active" : ""}"><div class="provider-name">${info.icon} ${info.name}</div><div class="model-name">${info.model}</div><div class="model-role">${info.role}</div><div class="model-status ${isDown ? "off" : "ok"}">${isDown ? "Circuit Open" : "Active"}${circuit ? ` (${circuit.failures} failures)` : ""}</div></div>`;
      }).join("");
    }
    const budget = status.budget || {};
    const used = budget.dailyTokens || 0, limit = budget.dailyLimit || 1000000;
    const bu = $("#budget-used"); if (bu) bu.textContent = `${used.toLocaleString()} / ${limit.toLocaleString()}`;
    const bf = $("#budget-fill"); if (bf) bf.style.width = `${Math.min(100, (used / limit) * 100).toFixed(1)}%`;
  } catch (err) { const g = $("#model-provider-grid"); if (g) g.innerHTML = `<div class="activity-empty">Error: ${esc(err.message)}</div>`; }
}

/* ═══ LISTENERS ═══ */
function setupListeners() {
  // Navigation
  $$(".hud-nav-btn[data-page]").forEach(btn => btn.addEventListener("click", () => switchPage(btn.getAttribute("data-page"))));
  const brand = $(".hud-brand"); if (brand) brand.addEventListener("click", () => switchPage("home"));

  // More menu
  const btnMore = $("#btn-more");
  if (btnMore) btnMore.addEventListener("click", (e) => {
    e.stopPropagation();
    $("#more-menu").classList.toggle("hidden");
  });
  document.addEventListener("click", (e) => {
    const mm = $("#more-menu");
    if (mm && !mm.classList.contains("hidden") && !mm.contains(e.target) && e.target !== btnMore) mm.classList.add("hidden");
  });
  $$(".more-item[data-page]").forEach(btn => btn.addEventListener("click", () => switchPage(btn.getAttribute("data-page"))));
  const moreApk = $("#more-apk");
  if (moreApk) moreApk.addEventListener("click", () => { const u = state.data?.apkUrl || DEFAULT_APK_URL; window.open(u, "_blank"); });

  // Settings button
  const btnSettings = $("#btn-settings");
  if (btnSettings) btnSettings.addEventListener("click", () => switchPage("settings"));

  // Command palette
  const btnCmd = $("#btn-cmd-trigger");
  if (btnCmd) btnCmd.addEventListener("click", openCmdPalette);
  const cmdBackdrop = $("#cmd-backdrop");
  if (cmdBackdrop) cmdBackdrop.addEventListener("click", closeCmdPalette);
  const cmdInput = $("#cmd-input");
  if (cmdInput) {
    cmdInput.addEventListener("input", (e) => renderCmdResults(e.target.value));
    cmdInput.addEventListener("keydown", (e) => {
      const items = $$(".cmd-item");
      if (e.key === "ArrowDown") { e.preventDefault(); state.cmdIndex = Math.min(state.cmdIndex + 1, items.length - 1); items.forEach((it, i) => it.classList.toggle("selected", i === state.cmdIndex)); }
      if (e.key === "ArrowUp") { e.preventDefault(); state.cmdIndex = Math.max(state.cmdIndex - 1, 0); items.forEach((it, i) => it.classList.toggle("selected", i === state.cmdIndex)); }
      if (e.key === "Enter" && state.cmdIndex >= 0) { e.preventDefault(); items[state.cmdIndex]?.click(); }
      if (e.key === "Escape") closeCmdPalette();
    });
  }

  // Keyboard shortcuts
  document.addEventListener("keydown", (e) => {
    if ((e.ctrlKey || e.metaKey) && e.key === "k") { e.preventDefault(); openCmdPalette(); }
    if (e.key === "Escape") closeCmdPalette();
    // Single-key shortcuts (when not in input)
    if (["INPUT", "TEXTAREA", "SELECT"].includes(document.activeElement?.tagName)) return;
    if (e.key === "c") switchPage("chat");
    if (e.key === "p") switchPage("control");
    if (e.key === "m") switchPage("memory");
    if (e.key === "a") switchPage("agent");
    if (e.key === "h") switchPage("home");
  });

  // Home command
  const homeCmdForm = $("#home-command-form");
  if (homeCmdForm) homeCmdForm.addEventListener("submit", (e) => { e.preventDefault(); const inp = $("#home-command-input"); const msg = inp.value; inp.value = ""; sendCommand(msg); });
  $$(".qa-btn[data-cmd]").forEach(btn => btn.addEventListener("click", () => sendCommand(btn.getAttribute("data-cmd"))));

  // Chat
  const chatForm = $("#chat-form");
  if (chatForm) chatForm.addEventListener("submit", (e) => { e.preventDefault(); const inp = $("#chat-input"); const msg = inp.value; inp.value = ""; sendChatMessage(msg); });
  const btnClearChat = $("#btn-clear-chat");
  if (btnClearChat) btnClearChat.addEventListener("click", () => { const body = $("#chat-messages"); if (body) body.innerHTML = `<div class="chat-empty" id="chat-empty"><div class="chat-empty-reactor"><div class="reactor-ring r1"></div><div class="reactor-ring r2"></div><div class="reactor-core">J</div></div><div class="chat-empty-title">How can I help?</div><div class="chat-empty-hints"><button class="hint-chip" data-hint="What's on my schedule today?">What's on my schedule?</button><button class="hint-chip" data-hint="Summarize my notifications">Summarize notifications</button><button class="hint-chip" data-hint="Turn on DND for 1 hour">DND for 1 hour</button></div></div>`; state.chatHistory = []; bindHintChips(); });
  bindHintChips();

  // Control
  const cmdForm = $("#command-form");
  if (cmdForm) cmdForm.addEventListener("submit", (e) => { e.preventDefault(); sendCommand($("#command-input").value); });
  $$("[data-quick-cmd]").forEach(btn => btn.addEventListener("click", () => sendCommand(btn.getAttribute("data-quick-cmd"))));

  // Quick open
  const quickOpen = $("#quick-open-form");
  if (quickOpen) quickOpen.addEventListener("submit", (e) => { e.preventDefault(); const app = $("#quick-app-name").value.trim(); if (app) { $("#quick-app-name").value = ""; sendCommand(`Open ${app}`); } });

  // Segmented controls
  $$("[data-msg-type]").forEach(btn => btn.addEventListener("click", () => {
    $$("[data-msg-type]").forEach(b => b.classList.remove("active"));
    btn.classList.add("active");
    const hidden = $("#quick-msg-type"); if (hidden) hidden.value = btn.getAttribute("data-msg-type");
    const to = $("#quick-msg-to"); const txt = $("#quick-msg-text");
    if (to && txt) {
      const type = btn.getAttribute("data-msg-type");
      to.placeholder = type === "call" ? "Number to call" : type === "speak" ? "" : "To (name/number)";
      txt.placeholder = type === "call" ? "" : type === "speak" ? "Text to speak..." : "Message...";
      to.style.display = type === "speak" ? "none" : "";
      txt.style.display = type === "call" ? "none" : "";
    }
  }));
  $$("[data-sched]").forEach(btn => btn.addEventListener("click", () => {
    $$("[data-sched]").forEach(b => b.classList.remove("active"));
    btn.classList.add("active");
    const type = btn.getAttribute("data-sched");
    const hidden = $("#sched-type"); if (hidden) hidden.value = type;
    const time = $("#sched-time"); const mins = $("#sched-minutes");
    if (time && mins) { time.classList.toggle("hidden", type === "delay"); mins.classList.toggle("hidden", type !== "delay"); }
  }));
  $$("[data-rule]").forEach(btn => btn.addEventListener("click", () => {
    $$("[data-rule]").forEach(b => b.classList.remove("active"));
    btn.classList.add("active");
    const type = btn.getAttribute("data-rule");
    const hidden = $("#rule-trigger"); if (hidden) hidden.value = type;
    const cond = $("#rule-cond-val");
    if (cond) cond.placeholder = type === "battery" ? "Threshold (e.g. 20)" : type === "wifi" ? "Wi-Fi name" : "Sender name (e.g. Mom)";
  }));

  // Sliders
  const qb = $("#quick-brightness");
  if (qb) { qb.addEventListener("input", e => { const v = $("#quick-bright-val"); if (v) v.textContent = `${e.target.value}%`; }); qb.addEventListener("change", e => sendCommand(`Set brightness to ${e.target.value}%`)); }
  const qv = $("#quick-volume");
  if (qv) { qv.addEventListener("input", e => { const v = $("#quick-vol-val"); if (v) v.textContent = `${e.target.value}%`; }); qv.addEventListener("change", e => sendCommand(`Set volume to ${e.target.value}%`)); }

  // Message form
  const quickMsg = $("#quick-msg-form");
  if (quickMsg) quickMsg.addEventListener("submit", (e) => {
    e.preventDefault();
    const kind = $("#quick-msg-type")?.value || "whatsapp";
    const to = $("#quick-msg-to")?.value.trim();
    const msg = $("#quick-msg-text")?.value.trim();
    let prompt = "";
    if (kind === "call") { if (!to) return showToast("Enter number"); prompt = `Call ${to}`; }
    else if (kind === "speak") { if (!msg) return showToast("Enter text"); prompt = `Say ${msg}`; }
    else if (kind === "sms") { if (!to || !msg) return showToast("Enter recipient and message"); prompt = `Send SMS to ${to} saying ${msg}`; }
    else { if (!to || !msg) return showToast("Enter recipient and message"); prompt = `Open WhatsApp and message ${to} that ${msg}`; }
    if ($("#quick-msg-text")) $("#quick-msg-text").value = "";
    sendCommand(prompt);
  });

  // Alarm / Nav
  const alarmForm = $("#quick-alarm-form");
  if (alarmForm) alarmForm.addEventListener("submit", (e) => { e.preventDefault(); sendCommand(`Set an alarm for ${$("#quick-alarm-time")?.value || "06:30"}`); });
  const navForm = $("#quick-nav-form");
  if (navForm) navForm.addEventListener("submit", (e) => { e.preventDefault(); const q = $("#quick-nav-query")?.value.trim(); if (q) { $("#quick-nav-query").value = ""; sendCommand(`Navigate to ${q}`); } });
  const btnYt = $("#btn-quick-yt");
  if (btnYt) btnYt.addEventListener("click", () => { const q = $("#quick-nav-query")?.value.trim(); if (q) { $("#quick-nav-query").value = ""; sendCommand(`Play ${q} on YouTube`); } });

  // Memory
  const btnRefreshMem = $("#btn-refresh-memory");
  if (btnRefreshMem) btnRefreshMem.addEventListener("click", loadMemory);
  const memForm = $("#memory-add-form");
  if (memForm) memForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const content = $("#mem-content-input")?.value.trim();
    if (!content) return showToast("Enter content");
    try {
      await api("/api/memory/remember", { method: "POST", body: JSON.stringify({ content, type: $("#mem-type-select")?.value || "fact", importance: 7 }) });
      if ($("#mem-content-input")) $("#mem-content-input").value = "";
      showToast("Memory saved"); loadMemory();
    } catch (err) { showToast(err.message); }
  });

  // Agent
  const agentForm = $("#agent-run-form");
  if (agentForm) agentForm.addEventListener("submit", (e) => { e.preventDefault(); const goal = $("#agent-goal-input")?.value.trim(); if (goal) { runAgent(goal); if ($("#agent-goal-input")) $("#agent-goal-input").value = ""; } });
  const goalForm = $("#goal-form");
  if (goalForm) goalForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const value = $("#goal-input")?.value.trim();
    if (!value) return;
    try {
      await api("/api/goals", { method: "POST", body: JSON.stringify({ title: value, deviceId: state.selectedDeviceId }) });
      if ($("#goal-input")) $("#goal-input").value = "";
      showToast("Goal added"); refreshAgentPage();
    } catch (err) { showToast(err.message); }
  });

  // Models
  const btnRefreshModels = $("#btn-refresh-models");
  if (btnRefreshModels) btnRefreshModels.addEventListener("click", loadModels);

  // Schedules
  const schedForm = $("#schedule-form");
  if (schedForm) schedForm.addEventListener("submit", (e) => {
    e.preventDefault();
    const type = $("#sched-type")?.value || "daily";
    const action = $("#sched-prompt")?.value.trim();
    if (!action) return showToast("Enter an action");
    let prompt = "";
    if (type === "delay") prompt = `In ${Math.max(1, Number($("#sched-minutes")?.value || 5))} minutes ${action}`;
    else if (type === "weekday") prompt = `Every weekday at ${$("#sched-time")?.value || "08:30"} ${action}`;
    else prompt = `Every day at ${$("#sched-time")?.value || "08:30"} ${action}`;
    if ($("#sched-prompt")) $("#sched-prompt").value = "";
    sendCommand(prompt);
  });

  // Rules
  const ruleForm = $("#rule-form");
  if (ruleForm) ruleForm.addEventListener("submit", (e) => {
    e.preventDefault();
    const trigger = $("#rule-trigger")?.value || "whatsapp";
    const cond = $("#rule-cond-val")?.value.trim();
    const action = $("#rule-action")?.value.trim();
    if (!action) return showToast("Enter action");
    let prompt = "";
    if (trigger === "battery") prompt = `When battery drops below ${cond || "20"}%, ${action}`;
    else if (trigger === "wifi") prompt = `When Wi-Fi connects to ${cond || "Office-5G"}, ${action}`;
    else prompt = cond ? `When I get a WhatsApp message from ${cond}, ${action}` : `When I get a WhatsApp message, ${action}`;
    if ($("#rule-action")) $("#rule-action").value = "";
    sendCommand(prompt);
  });

  // Recipes
  const recipeSel = $("#recipe-select");
  if (recipeSel) recipeSel.addEventListener("change", () => {
    const preview = $("#recipe-preview");
    const recipes = state.data?.automationCatalog || [];
    if (preview) preview.textContent = recipes.find(r => r.id === recipeSel.value)?.description || "";
  });
  for (const verb of ["enable", "disable"]) {
    const btn = $(`#recipe-${verb}`);
    if (btn) btn.addEventListener("click", () => { const id = recipeSel?.value; if (id) sendCommand(`${verb} automation ${id}`); });
  }

  // Copy buttons
  const btnCopyOrigin = $("#btn-copy-origin");
  if (btnCopyOrigin) btnCopyOrigin.addEventListener("click", () => copyText($("#connect-origin")?.textContent || "", "URL"));
  const btnCopyToken = $("#btn-copy-token");
  if (btnCopyToken) btnCopyToken.addEventListener("click", () => copyText($("#connect-token")?.textContent || "", "Token"));

  // Safety toggle
  const safetyToggle = $("#safety-toggle");
  if (safetyToggle) safetyToggle.addEventListener("change", async (e) => {
    try { await api("/api/settings", { method: "POST", body: JSON.stringify({ confirm_sensitive_actions: e.target.checked }) }); showToast("Safety saved"); refreshState(); } catch (err) { showToast(err.message); }
  });

  // Settings form
  const settingsForm = $("#settings-form");
  if (settingsForm) settingsForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    try {
      await api("/api/settings", { method: "POST", body: JSON.stringify({ timezone: $("#set-timezone")?.value.trim() || "Asia/Kolkata", llm_config: { enabled: $("#set-llm-enabled")?.checked, baseUrl: $("#set-llm-url")?.value.trim(), model: $("#set-llm-model")?.value.trim(), apiKey: $("#set-llm-key")?.value.trim() } }) });
      showToast("Settings saved"); refreshState();
    } catch (err) { showToast(err.message); }
  });

  // Populate settings (once data loads)
  const populateSettings = setInterval(() => {
    const s = state.data?.settings; if (!s) return;
    const set = (id, v) => { const el = $(id); if (el) el.value = v; };
    set("#set-timezone", s.timezone || "Asia/Kolkata");
    const en = $("#set-llm-enabled"); if (en) en.checked = !!s.llm_config?.enabled;
    set("#set-llm-url", s.llm_config?.baseUrl || "https://api.openai.com/v1/chat/completions");
    set("#set-llm-model", s.llm_config?.model || "gpt-4o-mini");
    set("#set-llm-key", s.llm_config?.apiKey || "");
    clearInterval(populateSettings);
  }, 300);

  // Device selector
  const devSel = $("#device-selector");
  if (devSel) devSel.addEventListener("change", (e) => { state.selectedDeviceId = e.target.value; renderAll(); });

  // Mic
  const SR = window.SpeechRecognition || window.webkitSpeechRecognition;
  const micBtn = $("#btn-mic");
  if (SR && micBtn) {
    const rec = new SR(); rec.lang = "en-US"; rec.interimResults = false;
    micBtn.addEventListener("click", () => { micBtn.classList.add("listening"); rec.start(); });
    rec.onresult = (ev) => { const t = ev.results?.[0]?.[0]?.transcript || ""; const ci = $("#command-input"); if (ci) ci.value = t; micBtn.classList.remove("listening"); if (t) sendCommand(t); };
    rec.onerror = () => micBtn.classList.remove("listening");
    rec.onend = () => micBtn.classList.remove("listening");
  } else if (micBtn) micBtn.title = "Speech API unavailable";

  // Simulator buttons
  const simBtns = {
    "btn-sim-whatsapp": async () => { await api("/api/notifications", { method: "POST", body: JSON.stringify({ deviceId: "sim-pixel-9", fromSimulator: true, app: "WhatsApp", sender: "Mom", text: "Beta, have you reached?" }) }); showToast("Simulated WhatsApp"); refreshState(); },
    "btn-sim-low-bat": async () => { await api("/api/devices/sim-pixel-9/telemetry", { method: "POST", body: JSON.stringify({ battery: 15 }) }); showToast("Battery 15%"); refreshState(); },
    "btn-sim-wifi": async () => { await api("/api/devices/sim-pixel-9/telemetry", { method: "POST", body: JSON.stringify({ wifi: "Office-5G" }) }); showToast("Wi-Fi Office-5G"); refreshState(); },
    "btn-sim-toggle-lock": async () => { const sim = (state.data?.devices || []).find(d => d.id === "sim-pixel-9"); const next = !sim?.telemetry?.locked; await api("/api/devices/sim-pixel-9/telemetry", { method: "POST", body: JSON.stringify({ locked: next }) }); showToast(next ? "Locked" : "Unlocked"); refreshState(); },
  };
  for (const [id, fn] of Object.entries(simBtns)) { const el = $(`#${id}`); if (el) el.addEventListener("click", fn); }

  // Global click delegation (approve/cancel/toggle/delete)
  document.addEventListener("click", async (e) => {
    const goto = e.target.getAttribute("data-page");
    if (goto && !e.target.closest(".hud-nav-btn") && !e.target.closest(".more-item")) { switchPage(goto); return; }
    const approve = e.target.getAttribute("data-approve");
    if (approve) { await api(`/api/commands/${encodeURIComponent(approve)}/approve`, { method: "POST" }); showToast("Approved"); return refreshState(); }
    const cancel = e.target.getAttribute("data-cancel");
    if (cancel) { await api(`/api/commands/${encodeURIComponent(cancel)}/cancel`, { method: "POST" }); showToast("Cancelled"); return refreshState(); }
    const tt = e.target.getAttribute("data-toggle-task");
    if (tt) { await api(`/api/tasks/${encodeURIComponent(tt)}/toggle`, { method: "POST" }); return refreshState(); }
    const dt = e.target.getAttribute("data-delete-task");
    if (dt) { await api(`/api/tasks/${encodeURIComponent(dt)}`, { method: "DELETE" }); return refreshState(); }
    const tr = e.target.getAttribute("data-toggle-rule");
    if (tr) { await api(`/api/rules/${encodeURIComponent(tr)}/toggle`, { method: "POST" }); return refreshState(); }
    const dr = e.target.getAttribute("data-delete-rule");
    if (dr) { await api(`/api/rules/${encodeURIComponent(dr)}`, { method: "DELETE" }); return refreshState(); }
    const dm = e.target.getAttribute("data-del-mem");
    if (dm) { try { await api(`/api/memory/delete?id=${encodeURIComponent(dm)}`, { method: "DELETE" }); showToast("Memory deleted"); loadMemory(); } catch (err) { showToast(err.message); } }
    const forgetId = e.target.getAttribute("data-forget");
    if (forgetId) { try { await api("/api/memory", { method: "DELETE", body: JSON.stringify({ id: forgetId }) }); showToast("Forgotten"); refreshAgentPage(); } catch (err) { showToast(err.message); } }
  });
}

function bindHintChips() {
  $$(".hint-chip").forEach(btn => btn.addEventListener("click", () => { const hint = btn.getAttribute("data-hint"); if (hint) sendChatMessage(hint); }));
}

/* ═══ INIT ═══ */
function initApp() {
  try { initParticles(); } catch (e) { console.warn("Particles:", e); }
  try { updateClock(); setInterval(updateClock, 30000); } catch (e) { console.warn("Clock:", e); }
  try { setupListeners(); } catch (e) { console.warn("Listeners:", e); }
  // Chat is default page — no need to load home data
  try { refreshState(); } catch (e) { console.warn("Refresh:", e); }
  setInterval(() => { try { refreshState(); } catch (e) {} }, 3000);
}

/* ═══ AUTH (Login & Sign Up) ═══ */
function showAuthCard(cardId) {
  ["auth-login", "auth-signup", "auth-operator"].forEach(id => {
    const el = $(`#${id}`);
    if (el) el.classList.toggle("hidden", id !== cardId);
  });
}
function showAuthError(id, msg) {
  const el = $(`#${id}`);
  if (el) { el.textContent = msg; el.classList.remove("hidden"); }
}
function hideAuthError(id) {
  const el = $(`#${id}`);
  if (el) el.classList.add("hidden");
}
function startApp(token) {
  if (appStarted) return; // Prevent double-start
  appStarted = true;
  operatorToken = token;
  localStorage.setItem("jarvis_token", token);
  const ac = $("#auth-container"); if (ac) ac.classList.add("hidden");
  runBootSequence();
}

// Toggle login ↔ signup
const btnShowSignup = $("#btn-show-signup");
if (btnShowSignup) btnShowSignup.addEventListener("click", () => { hideAuthError("login-error"); showAuthCard("auth-signup"); $("#signup-name")?.focus(); });
const btnShowLogin = $("#btn-show-login");
if (btnShowLogin) btnShowLogin.addEventListener("click", () => { hideAuthError("signup-error"); showAuthCard("auth-login"); $("#login-email")?.focus(); });
const btnOperatorLogin = $("#btn-operator-login");
if (btnOperatorLogin) btnOperatorLogin.addEventListener("click", () => { hideAuthError("login-error"); showAuthCard("auth-operator"); });
const btnBackLogin = $("#btn-back-login");
if (btnBackLogin) btnBackLogin.addEventListener("click", () => { hideAuthError("operator-error"); showAuthCard("auth-login"); });

// Login form
const loginForm = $("#login-form");
if (loginForm) loginForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  hideAuthError("login-error");
  const btn = $("#btn-login");
  if (btn) { btn.textContent = "Logging in..."; btn.disabled = true; }
  try {
    const res = await fetch("/api/auth/login", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email: $("#login-email")?.value.trim(), password: $("#login-password")?.value })
    });
    const data = await res.json();
    if (data.ok) {
      startApp(data.token);
    } else {
      showAuthError("login-error", data.error || "Login failed");
    }
  } catch (err) {
    showAuthError("login-error", `Connection error: ${err.message}`);
  } finally {
    if (btn) { btn.textContent = "Log In"; btn.disabled = false; }
  }
});

// Sign-up form
const signupForm = $("#signup-form");
if (signupForm) signupForm.addEventListener("submit", async (e) => {
  e.preventDefault();
  hideAuthError("signup-error");
  const password = $("#signup-password")?.value;
  const confirm = $("#signup-confirm")?.value;
  if (password !== confirm) { showAuthError("signup-error", "Passwords don't match"); return; }
  const btn = $("#btn-signup");
  if (btn) { btn.textContent = "Creating..."; btn.disabled = true; }
  try {
    const res = await fetch("/api/auth/register", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ name: $("#signup-name")?.value.trim(), email: $("#signup-email")?.value.trim(), password })
    });
    const data = await res.json();
    if (data.ok) {
      startApp(data.token);
    } else {
      showAuthError("signup-error", data.error || "Sign up failed");
    }
  } catch (err) {
    showAuthError("signup-error", `Connection error: ${err.message}`);
  } finally {
    if (btn) { btn.textContent = "Create Account"; btn.disabled = false; }
  }
});

// Operator token form (legacy)
const operatorForm = $("#operator-login");
if (operatorForm) operatorForm.addEventListener("submit", (e) => {
  e.preventDefault();
  const token = $("#operator-token")?.value;
  if (token) startApp(token);
});

// Check for existing session on load
(function checkSession() {
  const saved = localStorage.getItem("jarvis_token");
  if (saved && !appStarted) {
    // Verify token is still valid
    fetch("/api/auth/me", { headers: { Authorization: `Bearer ${saved}` } })
      .then(r => r.json())
      .then(data => {
        // Only auto-login if app hasn't started yet (prevents race condition)
        if (data.ok && !appStarted) startApp(saved);
        // Don't remove token on failure — user might be logging in right now
        // Token removal only happens on explicit logout
      })
      .catch(() => {
        // Network error — don't remove token, just don't auto-login
      });
  }
  // Auto-skip if token in URL (for dev)
  const urlParams = new URLSearchParams(window.location.search);
  if (urlParams.get("token") && !appStarted) startApp(urlParams.get("token"));
})();

/* ═══ APK DOWNLOAD POPUP ═══ */
(function setupApkPopup() {
  const popup = $("#apk-popup");
  if (!popup) return;
  
  const closeBtn = $("#apk-popup-close");
  const dismissBtn = $("#apk-popup-dismiss");
  const backdrop = $("#apk-popup-backdrop");
  const downloadBtn = $("#apk-popup-download");
  
  // Check if already dismissed in this session
  const dismissed = sessionStorage.getItem("apk_popup_dismissed");
  if (dismissed) return;
  
  // Show popup after dashboard loads (2 second delay)
  function showPopup() {
    const app = $("#app");
    if (app && app.classList.contains("hidden")) {
      // App not ready yet, retry
      setTimeout(showPopup, 500);
      return;
    }
    popup.classList.remove("hidden");
    // Update download link
    const url = state.data?.apkUrl || DEFAULT_APK_URL;
    if (downloadBtn) downloadBtn.href = url;
  }
  
  // Delay popup to show after boot sequence
  setTimeout(showPopup, 2500);
  
  function hidePopup() {
    popup.classList.add("hidden");
    sessionStorage.setItem("apk_popup_dismissed", "1");
  }
  
  if (closeBtn) closeBtn.addEventListener("click", hidePopup);
  if (dismissBtn) dismissBtn.addEventListener("click", hidePopup);
  if (backdrop) backdrop.addEventListener("click", hidePopup);
  
  // Download button also closes popup
  if (downloadBtn) downloadBtn.addEventListener("click", () => {
    setTimeout(hidePopup, 500);
  });
})();
