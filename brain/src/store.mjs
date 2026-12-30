/**
 * MARCUS Persistence Store
 * - Uses Supabase PostgREST when SUPABASE_URL + SUPABASE_SERVICE_ROLE_KEY (or ANON_KEY) are set
 * - Falls back cleanly to local JSON file storage (brain/data/db.json) for local dev/testing
 */
import fs from "node:fs";
import path from "node:path";
import crypto from "node:crypto";
import { fileURLToPath } from "node:url";

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const DEFAULT_DB_PATH = path.resolve(__dirname, "../data/db.json");

export function makeId(prefix = "id") {
  return `${prefix}_${crypto.randomBytes(5).toString("hex")}`;
}

/**
 * Memory records ko ek hi shape me laata hai.
 * Mera extractor { kind, text, salience } likhta hai; merged PR #13 ka
 * MemoryEngine { type, content, importance } likhta hai — local mode me dono
 * ek hi `memories` array me rehte hain, isliye recall/summary se pehle normalize karo.
 */
export function normalizeMemory(m = {}) {
  const text = String(m.text ?? m.content ?? "").trim();
  const kind = m.kind || m.type || "fact";
  const salience = Number(m.salience ?? (m.importance != null ? m.importance / 10 : 0.5));
  const created = m.created_at || m.createdAt || new Date().toISOString();
  return {
    ...m,
    id: m.id || makeId("mem"),
    text,
    kind,
    salience,
    created_at: created,
    device_id: m.device_id ?? m.deviceId ?? null,
    private: m.private === true,
    source: m.source || "user"
  };
}

export function defaultSimulatorDevice() {
  const now = new Date().toISOString();
  return {
    id: "sim-pixel-9",
    name: "Android Phone Simulator",
    model: "Pixel 9 (Virtual Bridge)",
    type: "simulator",
    online: true,
    last_seen_at: now,
    capabilities: {
      accessibility: true,
      notifications: true,
      dnd: true,
      brightness: true,
      alarms: true
    },
    telemetry: {
      battery: 78,
      brightness: 65,
      dnd: false,
      locked: false,
      wifi: "Home-5G",
      activeApp: "Launcher",
      batterySaver: false,
      alarms: [],
      screenMessages: []
    },
    created_at: now
  };
}

function defaultLocalState() {
  const now = new Date().toISOString();
  return {
    settings: {
      id: "default",
      pairing_token: "",
      confirm_sensitive_actions: true,
      timezone: "Asia/Kolkata",
      operator_profile: { name: "Operator", callSign: "", title: "Personal assistant", language: "en-IN" },
      llm_config: {
        provider: "",
        baseUrl: "",
        model: "",
        apiKey: "",
        enabled: false
      },
      updated_at: now
    },
    devices: [defaultSimulatorDevice()],
    commands: [],
    scheduled_tasks: [],
    event_rules: [],
    notifications: [],
    // A fresh store has no saved notes or implied external deliveries.
    cloud_vault: [],
    memories: [],
    profiles: [],
    goals: [],
    agent_runs: [],
    capture_items: [],
    nudges: [],
    skills: [],
    sessions: [],
    users: [],
    traces: [],
    logs: [
      {
        id: "log_seed_1",
        level: "info",
        source: "brain",
        message: "Marcus local store initialized.",
        meta: null,
        created_at: now
      }
    ]
  };
}

export class LocalJsonStore {
  constructor(filePath = DEFAULT_DB_PATH) {
    this.filePath = filePath;
    this.mode = "local";
  }

  _read() {
    if (!fs.existsSync(this.filePath)) {
      const initial = defaultLocalState();
      this._write(initial);
      return initial;
    }
    const parsed = JSON.parse(fs.readFileSync(this.filePath, "utf8"));
    if (!Array.isArray(parsed.devices)) throw new Error("Invalid local database: devices missing");
    if (!parsed.devices.length) parsed.devices = [defaultSimulatorDevice()];
    return parsed;
  }

  _write(data) {
    fs.mkdirSync(path.dirname(this.filePath), { recursive: true });
    const temp = `${this.filePath}.${crypto.randomUUID()}.tmp`;
    try {
      fs.writeFileSync(temp, JSON.stringify(data, null, 2), { mode: 0o600 });
      fs.renameSync(temp, this.filePath);
    } finally { fs.rmSync(temp, { force: true }); }
  }

  // Raw access — MemoryEngine (merged PR #13) ka local fallback isi file ko use karta hai.
  readRaw() {
    return this._read();
  }

  writeRaw(data) {
    return this._write(data);
  }

  async getSettings() {
    return this._read().settings;
  }

  async updateSettings(patch) {
    const db = this._read();
    db.settings = {
      ...db.settings,
      ...patch,
      updated_at: new Date().toISOString()
    };
    this._write(db);
    return db.settings;
  }

  async listDevices() {
    return this._read().devices;
  }

  async getDevice(id) {
    return this._read().devices.find((d) => d.id === id) || null;
  }

  async upsertDevice(device) {
    const db = this._read();
    const idx = db.devices.findIndex((d) => d.id === device.id);
    const merged = {
      ...(idx >= 0 ? db.devices[idx] : { created_at: new Date().toISOString() }),
      ...device
    };
    if (idx >= 0) db.devices[idx] = merged;
    else db.devices.push(merged);
    this._write(db);
    return merged;
  }

  async listCommands(limit = 40, deviceId = null) {
    return this._read().commands
      .filter((command) => !deviceId || command.device_id === deviceId)
      .sort((a, b) => new Date(b.created_at) - new Date(a.created_at))
      .slice(0, limit);
  }

  async listPendingCommandsForDevice(deviceId) {
    return this._read().commands
      .filter((c) => c.device_id === deviceId && c.status === "queued")
      .sort((a, b) => new Date(a.created_at) - new Date(b.created_at));
  }

  async getCommand(id) {
    return this._read().commands.find((c) => c.id === id) || null;
  }

  async createCommand(cmd) {
    const db = this._read();
    const now = new Date().toISOString();
    const row = {
      created_at: now,
      updated_at: now,
      ...cmd
    };
    db.commands.unshift(row);
    db.commands = db.commands.slice(0, 100);
    this._write(db);
    return row;
  }

  async updateCommand(id, patch, expected) {
    const db = this._read();
    const idx = db.commands.findIndex((c) => c.id === id);
    if (idx < 0 || (expected && db.commands[idx].status !== expected)) return null;
    db.commands[idx] = {
      ...db.commands[idx],
      ...patch,
      updated_at: new Date().toISOString()
    };
    this._write(db);
    return db.commands[idx];
  }

  async listTasks() {
    return [...this._read().scheduled_tasks].sort(
      (a, b) => new Date(b.created_at) - new Date(a.created_at)
    );
  }

  async getTask(id) {
    return this._read().scheduled_tasks.find((t) => t.id === id) || null;
  }

  async createTask(task) {
    const db = this._read();
    const row = {
      created_at: new Date().toISOString(),
      run_count: 0,
      enabled: true,
      ...task
    };
    db.scheduled_tasks.unshift(row);
    this._write(db);
    return row;
  }

  async updateTask(id, patch, count) {
    const db = this._read();
    const idx = db.scheduled_tasks.findIndex((t) => t.id === id);
    if (idx < 0 || (count !== undefined && (!db.scheduled_tasks[idx].enabled || db.scheduled_tasks[idx].run_count !== count))) return null;
    db.scheduled_tasks[idx] = { ...db.scheduled_tasks[idx], ...patch };
    this._write(db);
    return db.scheduled_tasks[idx];
  }

  async deleteTask(id) {
    const db = this._read();
    db.scheduled_tasks = db.scheduled_tasks.filter((t) => t.id !== id);
    this._write(db);
    return true;
  }

  async listRules() {
    return [...this._read().event_rules].sort(
      (a, b) => new Date(b.created_at) - new Date(a.created_at)
    );
  }

  async getRule(id) {
    return this._read().event_rules.find((r) => r.id === id) || null;
  }

  async createRule(rule) {
    const db = this._read();
    const row = {
      created_at: new Date().toISOString(),
      hit_count: 0,
      enabled: true,
      ...rule
    };
    db.event_rules.unshift(row);
    this._write(db);
    return row;
  }

  async updateRule(id, patch) {
    const db = this._read();
    const idx = db.event_rules.findIndex((r) => r.id === id);
    if (idx < 0) return null;
    db.event_rules[idx] = { ...db.event_rules[idx], ...patch };
    this._write(db);
    return db.event_rules[idx];
  }

  async deleteRule(id) {
    const db = this._read();
    db.event_rules = db.event_rules.filter((r) => r.id !== id);
    this._write(db);
    return true;
  }

  async listNotifications(limit = 30, unreadDevice) {
    return [...this._read().notifications]
      .filter(n => !unreadDevice || (!n.read && n.device_id === unreadDevice))
      .sort((a, b) => new Date(b.received_at) - new Date(a.received_at))
      .slice(0, limit);
  }

  async hasRecentNotification({ device_id, app, sender, text }, since) {
    return this._read().notifications.some(n => n.device_id === device_id && n.app === app
      && n.sender === sender && n.text === text && n.received_at >= since);
  }

  // Also drops the log lines that older builds wrote with the message text.
  async deleteNotificationsBefore(cutoff) {
    const db = this._read();
    db.notifications = db.notifications.filter(n => n.received_at >= cutoff);
    db.logs = db.logs.filter(l => l.source !== "notification" || l.created_at >= cutoff);
    this._write(db);
  }

  async createNotification(notif) {
    const db = this._read();
    const row = {
      received_at: new Date().toISOString(),
      read: false,
      ...notif
    };
    db.notifications.unshift(row);
    db.notifications = db.notifications.slice(0, 100);
    this._write(db);
    return row;
  }

  async listVault(limit = 30) {
    return [...this._read().cloud_vault]
      .sort((a, b) => new Date(b.created_at) - new Date(a.created_at))
      .slice(0, limit);
  }

  async createVaultEntry(entry) {
    const db = this._read();
    const row = {
      created_at: new Date().toISOString(),
      ...entry
    };
    db.cloud_vault.unshift(row);
    this._write(db);
    return row;
  }

  async listLogs(limit = 60) {
    return [...this._read().logs]
      .sort((a, b) => new Date(b.created_at) - new Date(a.created_at))
      .slice(0, limit);
  }

  async addLog(level, source, message, meta = null) {
    const db = this._read();
    const row = {
      id: makeId("log"),
      level,
      source,
      message,
      meta,
      created_at: new Date().toISOString()
    };
    db.logs.unshift(row);
    db.logs = db.logs.slice(0, 150);
    this._write(db);
    return row;
  }

  // ---------- Marcus X: memory ----------
  async createMemory(memory) {
    const db = this._read();
    const row = { created_at: new Date().toISOString(), ...memory };
    db.memories.unshift(row);
    db.memories = db.memories.slice(0, 500);
    this._write(db);
    return row;
  }

  async listMemories(limit = 50, deviceId = null) {
    return [...this._read().memories]
      .filter((memory) => !deviceId || memory.device_id === deviceId)
      .map(normalizeMemory)
      .sort((a, b) => new Date(b.created_at) - new Date(a.created_at))
      .slice(0, limit);
  }

  async getMemory(id) {
    return this._read().memories.find((m) => m.id === id) || null;
  }

  async searchMemories(query, limit = 10, deviceId = null) {
    const terms = String(query || "").toLowerCase().split(/\s+/).filter(Boolean).slice(0, 8);
    if (!terms.length) return this.listMemories(limit, deviceId);
    const scored = this._read().memories
      .filter((memory) => !deviceId || memory.device_id === deviceId)
      .map((m) => {
        const text = String(m.text || "").toLowerCase();
        let matched = 0;
        for (const t of terms) if (text.includes(t)) matched += 1;
        if (!matched) return { m, score: 0 };
        return { m, score: matched + Number(m.salience || 0) * 0.1 };
      })
      .filter((x) => x.score > 0)
      .sort((a, b) => b.score - a.score);
    return scored.slice(0, limit).map((x) => x.m);
  }

  async deleteMemory(id) {
    const db = this._read();
    const before = db.memories.length;
    db.memories = db.memories.filter((m) => m.id !== id);
    this._write(db);
    return db.memories.length !== before;
  }

  async upsertProfile(profile) {
    const db = this._read();
    const idx = db.profiles.findIndex((p) => p.id === profile.id);
    const row = { updated_at: new Date().toISOString(), ...profile };
    if (idx >= 0) db.profiles[idx] = { ...db.profiles[idx], ...row };
    else db.profiles.push(row);
    this._write(db);
    return row;
  }

  async getProfiles() {
    return [...this._read().profiles].sort((a, b) => new Date(b.updated_at || b.created_at) - new Date(a.updated_at || a.created_at));
  }

  async deleteProfile(id) {
    const db = this._read();
    db.profiles = db.profiles.filter((p) => p.id !== id);
    this._write(db);
    return true;
  }

  // ---------- Marcus X: traces / cost ----------
  async addTrace(trace) {
    const db = this._read();
    const row = { created_at: new Date().toISOString(), ...trace };
    db.traces.unshift(row);
    db.traces = db.traces.slice(0, 500);
    this._write(db);
    return row;
  }

  async listTraces(limit = 50) {
    return [...this._read().traces]
      .sort((a, b) => new Date(b.created_at) - new Date(a.created_at))
      .slice(0, limit);
  }

  async sumTraceCostSince(sinceMs) {
    const since = Number(sinceMs || 0);
    return this._read().traces
      .filter((t) => new Date(t.created_at).getTime() >= since)
      .reduce((sum, t) => sum + Number(t.cost_usd || 0), 0);
  }

  // ---------- Marcus X: goals / nudges ----------
  async createGoal(goal) {
    const db = this._read();
    const row = { created_at: new Date().toISOString(), status: "active", ...goal };
    db.goals.unshift(row);
    this._write(db);
    return row;
  }

  async listGoals() {
    return [...this._read().goals].sort((a, b) => new Date(b.created_at) - new Date(a.created_at));
  }

  async getGoal(id) {
    return this._read().goals.find((g) => g.id === id) || null;
  }

  async updateGoal(id, patch) {
    const db = this._read();
    const idx = db.goals.findIndex((g) => g.id === id);
    if (idx < 0) return null;
    db.goals[idx] = { ...db.goals[idx], ...patch };
    this._write(db);
    return db.goals[idx];
  }

  async deleteGoal(id) {
    const db = this._read();
    db.goals = db.goals.filter((g) => g.id !== id);
    this._write(db);
    return true;
  }

  // ---------- Marcus Genius: persistent harness runs / checkpoints ----------
  async createAgentRun(row) {
    const db = this._read();
    const now = new Date().toISOString();
    const entry = { created_at: now, updated_at: now, status: "active", ...row };
    db.agent_runs.unshift(entry);
    db.agent_runs = db.agent_runs.slice(0, 100);
    this._write(db);
    return entry;
  }

  async listAgentRuns(limit = 30, deviceId = null) {
    const rows = [...(this._read().agent_runs || [])]
      .sort((a, b) => new Date(b.updated_at || b.created_at) - new Date(a.updated_at || a.created_at));
    return (deviceId ? rows.filter((r) => r.device_id === deviceId || r.device_id === "auto") : rows).slice(0, limit);
  }

  async getAgentRun(id) {
    return (this._read().agent_runs || []).find((r) => r.id === id) || null;
  }

  async updateAgentRun(id, patch) {
    const db = this._read();
    const idx = (db.agent_runs || []).findIndex((r) => r.id === id);
    if (idx < 0) return null;
    db.agent_runs[idx] = { ...db.agent_runs[idx], ...patch, updated_at: new Date().toISOString() };
    this._write(db);
    return db.agent_runs[idx];
  }

  // ---------- Solo founder / developer quick-capture board ----------
  async createCapture(row) {
    const db = this._read();
    const now = new Date().toISOString();
    const entry = { created_at: now, status: "open", ...row };
    db.capture_items.unshift(entry);
    db.capture_items = db.capture_items.slice(0, 300);
    this._write(db);
    return entry;
  }

  async listCaptures(limit = 200, deviceId = null) {
    const rows = [...(this._read().capture_items || [])]
      .sort((a, b) => new Date(b.created_at) - new Date(a.created_at));
    return (deviceId ? rows.filter((r) => r.device_id === deviceId || r.device_id === "auto") : rows).slice(0, limit);
  }

  async getCapture(id) {
    return (this._read().capture_items || []).find((r) => r.id === id) || null;
  }

  async updateCapture(id, patch) {
    const db = this._read();
    const idx = (db.capture_items || []).findIndex((r) => r.id === id);
    if (idx < 0) return null;
    db.capture_items[idx] = { ...db.capture_items[idx], ...patch };
    this._write(db);
    return db.capture_items[idx];
  }

  async createNudge(nudge) {
    const db = this._read();
    const row = { created_at: new Date().toISOString(), status: "pending", ...nudge };
    db.nudges.unshift(row);
    db.nudges = db.nudges.slice(0, 200);
    this._write(db);
    return row;
  }

  async listNudges(limit = 50) {
    return [...this._read().nudges]
      .sort((a, b) => new Date(b.created_at) - new Date(a.created_at))
      .slice(0, limit);
  }

  async updateNudge(id, patch) {
    const db = this._read();
    const idx = db.nudges.findIndex((n) => n.id === id);
    if (idx < 0) return null;
    db.nudges[idx] = { ...db.nudges[idx], ...patch };
    this._write(db);
    return db.nudges[idx];
  }

  async countNudgesSince(sinceMs) {
    const since = Number(sinceMs || 0);
    return this._read().nudges.filter((n) => new Date(n.created_at).getTime() >= since).length;
  }

  // ---------- Marcus X: skills ----------
  async createSkill(skill) {
    const db = this._read();
    const row = { created_at: new Date().toISOString(), enabled: true, ...skill };
    const idx = db.skills.findIndex((s) => s.id === row.id);
    if (idx >= 0) db.skills[idx] = { ...db.skills[idx], ...row };
    else db.skills.push(row);
    this._write(db);
    return row;
  }

  async listSkills() {
    return [...this._read().skills].sort((a, b) => new Date(b.created_at) - new Date(a.created_at));
  }

  async getSkill(id) {
    return this._read().skills.find((s) => s.id === id) || null;
  }

  async deleteSkill(id) {
    const db = this._read();
    db.skills = db.skills.filter((s) => s.id !== id);
    this._write(db);
    return true;
  }

  // ---------- Marcus X: chat sessions ----------
  async createSession(session) {
    const db = this._read();
    const row = { created_at: new Date().toISOString(), messages: [], ...session };
    db.sessions.unshift(row);
    db.sessions = db.sessions.slice(0, 100);
    this._write(db);
    return row;
  }

  async getSession(id) {
    return this._read().sessions.find((s) => s.id === id) || null;
  }

  async updateSession(id, patch) {
    const db = this._read();
    const idx = db.sessions.findIndex((s) => s.id === id);
    if (idx < 0) return null;
    db.sessions[idx] = { ...db.sessions[idx], ...patch, updated_at: new Date().toISOString() };
    this._write(db);
    return db.sessions[idx];
  }

  async listSessions(limit = 20) {
    return [...this._read().sessions]
      .sort((a, b) => new Date(b.updated_at || b.created_at) - new Date(a.updated_at || a.created_at))
      .slice(0, limit);
  }

  // ---------- Users (auth) ----------
  async createUser(user) {
    const db = this._read();
    const row = { id: makeId("usr"), created_at: new Date().toISOString(), ...user };
    db.users.push(row);
    this._write(db);
    return row;
  }

  async getUserByEmail(email) {
    return this._read().users.find((u) => u.email === email) || null;
  }

  async getUserById(id) {
    return this._read().users.find((u) => u.id === id) || null;
  }

  async updateUser(id, patch) {
    const db = this._read();
    const idx = db.users.findIndex((u) => u.id === id);
    if (idx < 0) return null;
    db.users[idx] = { ...db.users[idx], ...patch, updated_at: new Date().toISOString() };
    this._write(db);
    return db.users[idx];
  }
}

export class SupabaseRestStore {
  constructor(url, serviceKey) {
    this.baseUrl = String(url).replace(/\/+$/, "");
    this.apiKey = serviceKey;
    this.mode = "supabase";
  }

  async _rest(table, { method = "GET", query = "", body = null, prefer = "return=representation" } = {}) {
    // A column the deployment knows about but the project does not (PGRST204)
    // used to fail the whole command, so nothing executed. Drop the offending
    // field and retry instead: the row is still worth writing without it.
    let payload = body;
    for (let attempt = 0; ; attempt += 1) {
      const endpoint = `${this.baseUrl}/rest/v1/${table}${query ? `?${query}` : ""}`;
      const headers = {
        apikey: this.apiKey,
        Authorization: `Bearer ${this.apiKey}`,
        "Content-Type": "application/json",
        Prefer: prefer
      };
      const res = await fetch(endpoint, {
        method,
        headers,
        body: payload !== null && payload !== undefined ? JSON.stringify(payload) : undefined
      });
      if (!res.ok) {
        const errText = await res.text().catch(() => "");
        const drift = attempt < 3 && payload && typeof payload === "object" && !Array.isArray(payload) && errText.includes("PGRST204")
          ? /Could not find the '([^']+)' column/i.exec(errText)
          : null;
        const unknownColumn = drift && drift[1] ? drift : null;
        if (unknownColumn && Object.hasOwn(payload, unknownColumn[1])) {
          const next = { ...payload };
          delete next[unknownColumn[1]];
          payload = next;
          continue;
        }
        throw new Error(`Supabase ${method} ${table} failed (${res.status}): ${errText}`);
      }
      if (res.status === 204) return null;
      const text = await res.text();
      return text ? JSON.parse(text) : null;
    }
  }

  async getSettings() {
    const rows = await this._rest("jarvis_settings", {
      query: "id=eq.default&limit=1"
    });
    if (rows && rows.length > 0) return rows[0];
    const seeded = {
      id: "default",
      pairing_token: "",
      confirm_sensitive_actions: true,
      timezone: "Asia/Kolkata",
      operator_profile: { name: "Operator", callSign: "", title: "Personal assistant", language: "en-IN" },
      llm_config: {
        provider: "",
        baseUrl: "",
        model: "",
        apiKey: "",
        enabled: false
      }
    };
    const created = await this._rest("jarvis_settings", {
      method: "POST",
      body: seeded,
      prefer: "resolution=merge-duplicates,return=representation"
    });
    return created?.[0] || seeded;
  }

  async updateSettings(patch) {
    const current = await this.getSettings();
    const updated = {
      ...current,
      ...patch,
      updated_at: new Date().toISOString()
    };
    const rows = await this._rest("jarvis_settings", {
      method: "PATCH",
      query: "id=eq.default",
      body: updated
    });
    return rows?.[0] || updated;
  }

  async listDevices() {
    const rows = await this._rest("jarvis_devices", {
      query: "order=created_at.asc"
    });
    if (!rows || rows.length === 0) {
      const sim = defaultSimulatorDevice();
      const inserted = await this.upsertDevice(sim);
      return [inserted];
    }
    return rows;
  }

  async getDevice(id) {
    const rows = await this._rest("jarvis_devices", {
      query: `id=eq.${encodeURIComponent(id)}&limit=1`
    });
    return rows?.[0] || null;
  }

  async upsertDevice(device) {
    const rows = await this._rest("jarvis_devices", {
      method: "POST",
      query: "on_conflict=id",
      body: device,
      prefer: "resolution=merge-duplicates,return=representation"
    });
    return rows?.[0] || device;
  }

  async listCommands(limit = 40, deviceId = null) {
    const scope = deviceId ? `&device_id=eq.${encodeURIComponent(deviceId)}` : "";
    return (
      (await this._rest("jarvis_commands", {
        query: `order=created_at.desc&limit=${limit}${scope}`
      })) || []
    );
  }

  async listPendingCommandsForDevice(deviceId) {
    return (
      (await this._rest("jarvis_commands", {
        query: `device_id=eq.${encodeURIComponent(deviceId)}&status=eq.queued&order=created_at.asc`
      })) || []
    );
  }

  async getCommand(id) {
    const rows = await this._rest("jarvis_commands", {
      query: `id=eq.${encodeURIComponent(id)}&limit=1`
    });
    return rows?.[0] || null;
  }

  async createCommand(cmd) {
    const rows = await this._rest("jarvis_commands", {
      method: "POST",
      body: cmd
    });
    return rows?.[0] || cmd;
  }

  async updateCommand(id, patch, expected) {
    const rows = await this._rest("jarvis_commands", {
      method: "PATCH",
      query: `id=eq.${encodeURIComponent(id)}${expected ? `&status=eq.${expected}` : ""}`,
      body: { ...patch, updated_at: new Date().toISOString() }
    });
    return rows?.[0] || null;
  }

  async listTasks() {
    return (
      (await this._rest("jarvis_scheduled_tasks", {
        query: "order=created_at.desc"
      })) || []
    );
  }

  async getTask(id) {
    const rows = await this._rest("jarvis_scheduled_tasks", {
      query: `id=eq.${encodeURIComponent(id)}&limit=1`
    });
    return rows?.[0] || null;
  }

  async createTask(task) {
    const rows = await this._rest("jarvis_scheduled_tasks", {
      method: "POST",
      body: task
    });
    return rows?.[0] || task;
  }

  async updateTask(id, patch, count) {
    const rows = await this._rest("jarvis_scheduled_tasks", {
      method: "PATCH",
      query: `id=eq.${encodeURIComponent(id)}${count !== undefined ? `&enabled=eq.true&run_count=eq.${count}` : ""}`,
      body: patch
    });
    return rows?.[0] || null;
  }

  async deleteTask(id) {
    await this._rest("jarvis_scheduled_tasks", {
      method: "DELETE",
      query: `id=eq.${encodeURIComponent(id)}`
    });
    return true;
  }

  async listRules() {
    return (
      (await this._rest("jarvis_event_rules", {
        query: "order=created_at.desc"
      })) || []
    );
  }

  async getRule(id) {
    const rows = await this._rest("jarvis_event_rules", {
      query: `id=eq.${encodeURIComponent(id)}&limit=1`
    });
    return rows?.[0] || null;
  }

  async createRule(rule) {
    const rows = await this._rest("jarvis_event_rules", {
      method: "POST",
      body: rule
    });
    return rows?.[0] || rule;
  }

  async updateRule(id, patch) {
    const rows = await this._rest("jarvis_event_rules", {
      method: "PATCH",
      query: `id=eq.${encodeURIComponent(id)}`,
      body: patch
    });
    return rows?.[0] || null;
  }

  async deleteRule(id) {
    await this._rest("jarvis_event_rules", {
      method: "DELETE",
      query: `id=eq.${encodeURIComponent(id)}`
    });
    return true;
  }

  async listNotifications(limit = 30, unreadDevice) {
    return (
      (await this._rest("jarvis_notifications", {
        query: `order=received_at.desc&limit=${limit}${unreadDevice ? `&read=eq.false&device_id=eq.${encodeURIComponent(unreadDevice)}` : ""}`
      })) || []
    );
  }

  async hasRecentNotification({ device_id, app, sender, text }, since) {
    // Filter text here rather than in the URL: messages can be long.
    const rows = await this._rest("jarvis_notifications", {
      query: `select=sender,text&device_id=eq.${encodeURIComponent(device_id)}&app=eq.${encodeURIComponent(app)}&received_at=gte.${encodeURIComponent(since)}&order=received_at.desc&limit=100`
    });
    return (rows || []).some(n => n.sender === sender && n.text === text);
  }

  // Also drops the log lines that older builds wrote with the message text.
  async deleteNotificationsBefore(cutoff) {
    const before = encodeURIComponent(cutoff);
    await this._rest("jarvis_notifications", { method: "DELETE", query: `received_at=lt.${before}`, prefer: "return=minimal" });
    await this._rest("jarvis_logs", { method: "DELETE", query: `source=eq.notification&created_at=lt.${before}`, prefer: "return=minimal" });
  }

  async createNotification(notif) {
    const rows = await this._rest("jarvis_notifications", {
      method: "POST",
      body: notif
    });
    return rows?.[0] || notif;
  }

  async listVault(limit = 30) {
    return (
      (await this._rest("jarvis_cloud_vault", {
        query: `order=created_at.desc&limit=${limit}`
      })) || []
    );
  }

  async createVaultEntry(entry) {
    const rows = await this._rest("jarvis_cloud_vault", {
      method: "POST",
      body: entry
    });
    return rows?.[0] || entry;
  }

  async listLogs(limit = 60) {
    return (
      (await this._rest("jarvis_logs", {
        query: `order=created_at.desc&limit=${limit}`
      })) || []
    );
  }

  async addLog(level, source, message, meta = null) {
    const row = {
      id: makeId("log"),
      level,
      source,
      message,
      meta,
      created_at: new Date().toISOString()
    };
    const rows = await this._rest("jarvis_logs", {
      method: "POST",
      body: row
    });
    return rows?.[0] || row;
  }

  // Naye tables optional hain (mock/purana schema) — fail ho to graceful fallback.
  async _safe(promise, fallback) {
    try {
      return await promise;
    } catch {
      return fallback;
    }
  }

  // ---------- Marcus X: memory ----------
  async createMemory(memory) {
    const rows = await this._safe(
      this._rest("jarvis_memories", { method: "POST", body: memory }),
      null
    );
    return rows?.[0] || memory;
  }

  async listMemories(limit = 50, deviceId = null) {
    const scope = deviceId ? `&device_id=eq.${encodeURIComponent(deviceId)}` : "";
    const rows = await this._safe(
      this._rest("jarvis_memories", { query: `order=created_at.desc&limit=${limit}${scope}` }),
      []
    );
    return (rows || []).map(normalizeMemory);
  }

  async getMemory(id) {
    const rows = await this._rest("jarvis_memories", {
      query: `id=eq.${encodeURIComponent(id)}&limit=1`
    });
    return rows?.[0] || null;
  }

  async searchMemories(query, limit = 10, deviceId = null) {
    const rows = await this.listMemories(200, deviceId);
    const terms = String(query || "").toLowerCase().split(/\s+/).filter(Boolean).slice(0, 8);
    if (!terms.length) return rows.slice(0, limit);
    return rows
      .map((m) => {
        const text = String(m.text || "").toLowerCase();
        let matched = 0;
        for (const t of terms) if (text.includes(t)) matched += 1;
        if (!matched) return { m, score: 0 };
        return { m, score: matched + Number(m.salience || 0) * 0.1 };
      })
      .filter((x) => x.score > 0)
      .sort((a, b) => b.score - a.score)
      .slice(0, limit)
      .map((x) => x.m);
  }

  async deleteMemory(id) {
    const rows = await this._rest("jarvis_memories", {
      method: "DELETE",
      query: `id=eq.${encodeURIComponent(id)}`
    });
    return Array.isArray(rows) && rows.length > 0;
  }

  async upsertProfile(profile) {
    const rows = await this._safe(
      this._rest("jarvis_profiles", {
        method: "POST",
        query: "on_conflict=id",
        body: profile,
        prefer: "resolution=merge-duplicates,return=representation"
      }),
      null
    );
    return rows?.[0] || profile;
  }

  async getProfiles() {
    const rows = await this._safe(
      this._rest("jarvis_profiles", { query: "order=updated_at.desc" }),
      []
    );
    return rows || [];
  }

  async deleteProfile(id) {
    await this._safe(
      this._rest("jarvis_profiles", { method: "DELETE", query: `id=eq.${encodeURIComponent(id)}` }),
      null
    );
    return true;
  }

  // ---------- Marcus X: traces / cost ----------
  async addTrace(trace) {
    // PostgREST rejects unknown columns. Keep this whitelist aligned with the
    // deployed jarvis_traces schema and let failures reach traceCall's logger.
    const row = {
      id: trace.id,
      session_id: trace.session_id ?? null,
      route: trace.route ?? null,
      task: trace.task ?? null,
      provider: trace.provider ?? null,
      model: trace.model ?? null,
      input_tokens: Number(trace.input_tokens || 0),
      output_tokens: Number(trace.output_tokens || 0),
      cache_read_tokens: Number(trace.cache_read_tokens || 0),
      cost_usd: Number(trace.cost_usd || 0),
      latency_ms: Math.round(Number(trace.latency_ms || 0)),
      prompt_hash: trace.prompt_hash ?? null,
      tool_calls: Array.isArray(trace.tool_calls) ? trace.tool_calls : [],
      error: trace.error ?? null,
      created_at: trace.created_at || new Date().toISOString()
    };
    const rows = await this._rest("jarvis_traces", { method: "POST", body: row });
    return rows?.[0] || row;
  }

  async listTraces(limit = 50) {
    const rows = await this._safe(
      this._rest("jarvis_traces", { query: `order=created_at.desc&limit=${limit}` }),
      []
    );
    return rows || [];
  }

  async sumTraceCostSince(sinceMs) {
    const iso = new Date(Number(sinceMs || 0)).toISOString();
    const rows = await this._safe(
      this._rest("jarvis_traces", {
        query: `created_at=gte.${encodeURIComponent(iso)}&select=sum(cost_usd)`
      }),
      []
    );
    return Number(rows?.[0]?.sum || 0);
  }

  // ---------- Marcus X: goals / nudges ----------
  async createGoal(goal) {
    const rows = await this._safe(this._rest("jarvis_goals", { method: "POST", body: goal }), null);
    return rows?.[0] || { status: "active", ...goal };
  }

  async listGoals() {
    const rows = await this._safe(
      this._rest("jarvis_goals", { query: "order=created_at.desc" }),
      []
    );
    return rows || [];
  }

  async getGoal(id) {
    const rows = await this._safe(
      this._rest("jarvis_goals", { query: `id=eq.${encodeURIComponent(id)}&limit=1` }),
      []
    );
    return rows?.[0] || null;
  }

  async updateGoal(id, patch) {
    const rows = await this._safe(
      this._rest("jarvis_goals", { method: "PATCH", query: `id=eq.${encodeURIComponent(id)}`, body: patch }),
      null
    );
    return rows?.[0] || null;
  }

  async deleteGoal(id) {
    await this._safe(
      this._rest("jarvis_goals", { method: "DELETE", query: `id=eq.${encodeURIComponent(id)}` }),
      null
    );
    return true;
  }

  // ---------- Marcus Genius: persistent harness runs / checkpoints ----------
  async createAgentRun(row) {
    const rows = await this._safe(this._rest("jarvis_agent_runs", { method: "POST", body: row }), null);
    return rows?.[0] || { status: "active", ...row };
  }

  async listAgentRuns(limit = 30, deviceId = null) {
    let query = `order=updated_at.desc&limit=${limit}`;
    if (deviceId) query += `&or=(device_id.eq.${encodeURIComponent(deviceId)},device_id.eq.auto)`;
    const rows = await this._safe(this._rest("jarvis_agent_runs", { query }), []);
    return rows || [];
  }

  async getAgentRun(id) {
    const rows = await this._safe(
      this._rest("jarvis_agent_runs", { query: `id=eq.${encodeURIComponent(id)}&limit=1` }),
      []
    );
    return rows?.[0] || null;
  }

  async updateAgentRun(id, patch) {
    const rows = await this._safe(
      this._rest("jarvis_agent_runs", { method: "PATCH", query: `id=eq.${encodeURIComponent(id)}`, body: { ...patch, updated_at: new Date().toISOString() } }),
      null
    );
    return rows?.[0] || null;
  }

  // ---------- Solo founder / developer quick-capture board ----------
  async createCapture(row) {
    const rows = await this._safe(this._rest("jarvis_capture_items", { method: "POST", body: row }), null);
    return rows?.[0] || { status: "open", ...row };
  }

  async listCaptures(limit = 200, deviceId = null) {
    let query = `order=created_at.desc&limit=${limit}`;
    if (deviceId) query += `&or=(device_id.eq.${encodeURIComponent(deviceId)},device_id.eq.auto)`;
    const rows = await this._safe(this._rest("jarvis_capture_items", { query }), []);
    return rows || [];
  }

  async getCapture(id) {
    const rows = await this._safe(
      this._rest("jarvis_capture_items", { query: `id=eq.${encodeURIComponent(id)}&limit=1` }),
      []
    );
    return rows?.[0] || null;
  }

  async updateCapture(id, patch) {
    const rows = await this._safe(
      this._rest("jarvis_capture_items", { method: "PATCH", query: `id=eq.${encodeURIComponent(id)}`, body: patch }),
      null
    );
    return rows?.[0] || null;
  }

  async createNudge(nudge) {
    const rows = await this._safe(this._rest("jarvis_nudges", { method: "POST", body: nudge }), null);
    return rows?.[0] || { status: "pending", ...nudge };
  }

  async listNudges(limit = 50) {
    const rows = await this._safe(
      this._rest("jarvis_nudges", { query: `order=created_at.desc&limit=${limit}` }),
      []
    );
    return rows || [];
  }

  async updateNudge(id, patch) {
    const rows = await this._safe(
      this._rest("jarvis_nudges", { method: "PATCH", query: `id=eq.${encodeURIComponent(id)}`, body: patch }),
      null
    );
    return rows?.[0] || null;
  }

  async countNudgesSince(sinceMs) {
    const rows = await this.listNudges(500);
    const since = Number(sinceMs || 0);
    return rows.filter((n) => new Date(n.created_at).getTime() >= since).length;
  }

  // ---------- Marcus X: skills ----------
  async createSkill(skill) {
    const rows = await this._safe(
      this._rest("jarvis_skills", {
        method: "POST",
        query: "on_conflict=id",
        body: skill,
        prefer: "resolution=merge-duplicates,return=representation"
      }),
      null
    );
    return rows?.[0] || { enabled: true, ...skill };
  }

  async listSkills() {
    const rows = await this._safe(
      this._rest("jarvis_skills", { query: "order=created_at.desc" }),
      []
    );
    return rows || [];
  }

  async getSkill(id) {
    const rows = await this._safe(
      this._rest("jarvis_skills", { query: `id=eq.${encodeURIComponent(id)}&limit=1` }),
      []
    );
    return rows?.[0] || null;
  }

  async deleteSkill(id) {
    await this._safe(
      this._rest("jarvis_skills", { method: "DELETE", query: `id=eq.${encodeURIComponent(id)}` }),
      null
    );
    return true;
  }

  // ---------- Marcus X: chat sessions ----------
  async createSession(session) {
    const rows = await this._safe(this._rest("jarvis_sessions", { method: "POST", body: session }), null);
    return rows?.[0] || { messages: [], ...session };
  }

  async getSession(id) {
    const rows = await this._safe(
      this._rest("jarvis_sessions", { query: `id=eq.${encodeURIComponent(id)}&limit=1` }),
      []
    );
    return rows?.[0] || null;
  }

  async updateSession(id, patch) {
    const rows = await this._safe(
      this._rest("jarvis_sessions", {
        method: "PATCH",
        query: `id=eq.${encodeURIComponent(id)}`,
        body: { ...patch, updated_at: new Date().toISOString() }
      }),
      null
    );
    return rows?.[0] || null;
  }

  async listSessions(limit = 20) {
    const rows = await this._safe(
      this._rest("jarvis_sessions", { query: `order=updated_at.desc&limit=${limit}` }),
      []
    );
    return rows || [];
  }

  // ---------- Users (auth) ----------
  async createUser(user) {
    const rows = await this._safe(
      this._rest("jarvis_users", { method: "POST", body: { ...user, id: user.id || makeId("usr"), created_at: new Date().toISOString() } }),
      null
    );
    return rows?.[0] || null;
  }

  async getUserByEmail(email) {
    const rows = await this._safe(
      this._rest("jarvis_users", { query: `email=eq.${encodeURIComponent(email)}&limit=1` }),
      []
    );
    return rows?.[0] || null;
  }

  async getUserById(id) {
    const rows = await this._safe(
      this._rest("jarvis_users", { query: `id=eq.${encodeURIComponent(id)}&limit=1` }),
      []
    );
    return rows?.[0] || null;
  }

  async updateUser(id, patch) {
    const rows = await this._safe(
      this._rest("jarvis_users", {
        method: "PATCH",
        query: `id=eq.${encodeURIComponent(id)}`,
        body: { ...patch, updated_at: new Date().toISOString() }
      }),
      null
    );
    return rows?.[0] || null;
  }
}

export function createStoreFromEnv(env = process.env) {
  const url = env.SUPABASE_URL;
  const key = env.SUPABASE_SERVICE_ROLE_KEY || env.SUPABASE_ANON_KEY;
  if (url && key) {
    return new SupabaseRestStore(url, key);
  }
  return new LocalJsonStore(env.JARVIS_DB_PATH || DEFAULT_DB_PATH);
}
