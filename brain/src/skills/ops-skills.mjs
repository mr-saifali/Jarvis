/**
 * Ops skills — the boring professional half of a personal agent: what did CI
 * say, what is deployed, what happened on this phone.
 *
 * Everything here is read-only except an explicit Vercel production deploy,
 * which needs a spoken "haan" like every other write.
 *
 *   VERCEL_TOKEN            required for Vercel reads/deploys
 *   SUPABASE_URL            reused from the store config
 *   SUPABASE_SERVICE_ROLE_KEY / SUPABASE_ANON_KEY
 */
const VERCEL_API = "https://api.vercel.com";
const DEFAULT_PROJECT = "prj_dpZGxaWOesWWkELv5F3ExlYandhQ";
const DEFAULT_TEAM = "team_zjaGr7S7kFMDyRiDBKFD9Kx6";
const CONFIRM_TTL_MS = 120_000;

const pending = new Map();

const short = (value, max = 260) => String(value ?? "").replace(/\s+/g, " ").trim().slice(0, max);

export function opsConfig(env = process.env) {
  return {
    vercelToken: String(env.VERCEL_TOKEN || "").trim(),
    projectId: String(env.VERCEL_PROJECT_ID || DEFAULT_PROJECT),
    teamId: String(env.VERCEL_TEAM_ID || DEFAULT_TEAM),
    supabaseUrl: String(env.SUPABASE_URL || "").replace(/\/$/, ""),
    supabaseKey: String(env.SUPABASE_SERVICE_ROLE_KEY || env.SUPABASE_ANON_KEY || "").trim()
  };
}

export function isOpsCommand(text) {
  const value = String(text || "").toLowerCase();
  return (
    /\bvercel\b/.test(value) ||
    /\bdeploy(?:ment)?\b/.test(value) ||
    /\bsupabase\b/.test(value) ||
    /\b(?:db|database)\s+(?:status|health|check)\b/.test(value) ||
    /\bcommand history\b/.test(value)
  );
}

async function vercel(config, path, { method = "GET", body = null, fetchImpl = fetch } = {}) {
  const url = `${VERCEL_API}${path}${path.includes("?") ? "&" : "?"}teamId=${config.teamId}`;
  const response = await fetchImpl(url, {
    method,
    headers: {
      Authorization: `Bearer ${config.vercelToken}`,
      "Content-Type": "application/json"
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  });
  const text = await response.text();
  let data = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = null;
  }
  if (!response.ok) {
    const error = new Error(
      response.status === 401 || response.status === 403
        ? `Vercel token galat ya permission nahi (${response.status}).`
        : data?.error?.message || `Vercel ${method} ${path} failed (${response.status})`
    );
    error.status = response.status;
    throw error;
  }
  return data;
}

async function supabase(config, path, { fetchImpl = fetch } = {}) {
  const response = await fetchImpl(`${config.supabaseUrl}/rest/v1${path}`, {
    headers: {
      apikey: config.supabaseKey,
      Authorization: `Bearer ${config.supabaseKey}`,
      Accept: "application/json"
    }
  });
  const text = await response.text();
  if (!response.ok) throw new Error(`Supabase ${response.status}: ${short(text, 120)}`);
  try {
    return text ? JSON.parse(text) : [];
  } catch {
    return [];
  }
}

async function deploymentStatus(config, fetchImpl) {
  const data = await vercel(config, `/v6/deployments?projectId=${config.projectId}&limit=1&target=production`, { fetchImpl });
  const deployment = (data?.deployments || [])[0];
  if (!deployment) return "Vercel pe koi production deployment nahi mili.";
  const state = deployment.state || deployment.readyState;
  return `Production: ${state} · ${deployment.url || deployment.id} · ${new Date(deployment.created).toISOString().slice(0, 16).replace("T", " ")}`;
}

async function triggerDeploy(config, fetchImpl) {
  const data = await vercel(config, `/v13/deployments`, {
    method: "POST",
    body: {
      name: "jarvis-brain",
      project: config.projectId,
      target: "production",
      gitSource: { type: "github", repoId: 1464916041, ref: "main" }
    },
    fetchImpl
  });
  return `Deploy start: ${data?.id || "unknown"} · ${data?.url || ""}`.trim();
}

async function commandHistory(config, fetchImpl) {
  const rows = await supabase(
    config,
    "/jarvis_commands?select=id,prompt,status,result_message,created_at&order=created_at.desc&limit=5",
    { fetchImpl }
  );
  if (!Array.isArray(rows) || !rows.length) return "Command history khaali hai.";
  return `Last commands:\n${rows
    .map((row) => `${short(row.prompt, 40)} → ${row.status}${row.result_message ? ` (${short(row.result_message, 50)})` : ""}`)
    .join("\n")}`;
}

async function databaseHealth(config, fetchImpl) {
  const rows = await supabase(config, "/devices?select=id,name,last_seen_at&limit=5", { fetchImpl });
  const count = Array.isArray(rows) ? rows.length : 0;
  return `Supabase reachable · ${count} device row(s)${rows?.[0]?.name ? ` · ${rows[0].name}` : ""}`;
}

async function ask(label, text, run) {
  pending.set("default", { label, run, at: Date.now() });
  return `${text}\nPakka? "haan" likhiye (2 minute me).`;
}

export function pendingOps(now = Date.now()) {
  const entry = pending.get("default");
  if (!entry) return null;
  if (now - entry.at > CONFIRM_TTL_MS) {
    pending.delete("default");
    return null;
  }
  return entry;
}

export function clearPendingOps() {
  pending.clear();
}

export async function runOpsSkill(text, { env = process.env, fetchImpl = fetch, now = Date.now() } = {}) {
  const message = String(text || "").trim();
  if (!message) return null;
  const lower = message.toLowerCase();
  const config = opsConfig(env);

  if (/^(?:haan|han|haa|yes|yep|ok|okay|karo|kar do|confirm)\b/.test(lower)) {
    const entry = pendingOps(now);
    if (!entry) return null;
    pending.delete("default");
    try {
      const summary = await entry.run();
      return { kind: "skill", skill: "ops", summary, status: "answered", ok: true };
    } catch (error) {
      return { kind: "skill", skill: "ops", summary: short(error?.message || error), status: "failed", ok: false };
    }
  }
  if (/^(?:nahi|no|cancel|rehne do|chhodo)\b/.test(lower) && pendingOps(now)) {
    pending.clear();
    return { kind: "skill", skill: "ops", summary: "Theek hai, cancel kar diya.", status: "answered", ok: true };
  }
  if (!isOpsCommand(message)) return null;

  try {
    if (/\bdeploy\b/i.test(lower) && !/\bstatus\b/i.test(lower)) {
      if (!config.vercelToken) {
        return { kind: "skill", skill: "ops", summary: "Deploy ke liye VERCEL_TOKEN chahiye (Vercel env me).", status: "failed", ok: false };
      }
      return {
        kind: "skill",
        skill: "ops",
        summary: await ask("deploy", "Brain ka production deploy start karunga (main branch).", () => triggerDeploy(config, fetchImpl)),
        status: "answered",
        ok: true
      };
    }
    if (/\bvercel\b|\bdeploy(?:ment)?\b/i.test(lower)) {
      if (!config.vercelToken) {
        return { kind: "skill", skill: "ops", summary: "Vercel padhne ke liye VERCEL_TOKEN chahiye.", status: "failed", ok: false };
      }
      return { kind: "skill", skill: "ops", summary: await deploymentStatus(config, fetchImpl), status: "answered", ok: true };
    }
    if (!config.supabaseUrl || !config.supabaseKey) {
      return { kind: "skill", skill: "ops", summary: "Supabase env (SUPABASE_URL / key) set nahi hai.", status: "failed", ok: false };
    }
    if (/\bcommand history\b|\bsupabase commands?\b/i.test(lower)) {
      return { kind: "skill", skill: "ops", summary: await commandHistory(config, fetchImpl), status: "answered", ok: true };
    }
    return { kind: "skill", skill: "ops", summary: await databaseHealth(config, fetchImpl), status: "answered", ok: true };
  } catch (error) {
    return { kind: "skill", skill: "ops", summary: short(error?.message || error), status: "failed", ok: false };
  }
}
