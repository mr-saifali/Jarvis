/**
 * MARCUS X — Skills registry (base).
 * Har skill ek manifest hai: scopes + risk + kind. Asli OAuth flows Phase 5 me;
 * abhi webhook/http skills chalti hain aur OAuth skills "connect" state return karti hain.
 * SSRF guard: private/local hosts allow nahi.
 */

export const BUILTIN_SKILLS = [
  {
    id: "http",
    name: "Custom webhook",
    description: "Authenticated HTTP request to a user-defined endpoint (GET/POST, JSON).",
    kind: "webhook",
    scopes: ["network"],
    risk: "sensitive",
    enabled: true,
    parameters: {
      type: "object",
      required: ["url"],
      properties: {
        url: { type: "string" },
        method: { type: "string", enum: ["GET", "POST", "PUT", "PATCH"] },
        body: { type: "object" },
        headers: { type: "object" }
      }
    }
  },
  {
    id: "gmail",
    name: "Gmail",
    description: "Read and send email. Requires OAuth connection.",
    kind: "oauth",
    scopes: ["read", "send"],
    risk: "sensitive",
    enabled: false
  },
  {
    id: "google-calendar",
    name: "Google Calendar",
    description: "Read events and create events. Requires OAuth connection.",
    kind: "oauth",
    scopes: ["read", "write"],
    risk: "sensitive",
    enabled: false
  },
  {
    id: "spotify",
    name: "Spotify",
    description: "Control playback and read now-playing. Requires OAuth connection.",
    kind: "oauth",
    scopes: ["read", "control"],
    risk: "safe",
    enabled: false
  },
  {
    id: "notion",
    name: "Notion",
    description: "Read and write Notion pages. Requires token connection.",
    kind: "oauth",
    scopes: ["read", "write"],
    risk: "sensitive",
    enabled: false
  },
  {
    id: "google-drive",
    name: "Google Drive",
    description: "Upload and list files. Requires OAuth connection.",
    kind: "oauth",
    scopes: ["read", "write"],
    risk: "sensitive",
    enabled: false
  },
  {
    id: "whatsapp",
    name: "WhatsApp",
    description: "Send messages via notification reply or Business API.",
    kind: "local",
    scopes: ["send"],
    risk: "sensitive",
    enabled: true
  }
];

export function listSkillManifests() {
  return BUILTIN_SKILLS.map(({ parameters, ...rest }) => ({ ...rest, parameters: parameters || null }));
}

export function getSkillManifest(id) {
  return BUILTIN_SKILLS.find((s) => s.id === id) || null;
}

const PRIVATE_HOST =
  /^(localhost|127\.|0\.|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|169\.254\.|\[?::1\]?|metadata\.google\.internal)/i;

export function isSafePublicUrl(rawUrl) {
  let url;
  try {
    url = new URL(String(rawUrl || ""));
  } catch {
    return false;
  }
  if (!/^https?:$/.test(url.protocol)) return false;
  if (PRIVATE_HOST.test(url.hostname)) return false;
  return true;
}

/** Webhook/http skill chalao (sirf public http(s), timeout ke saath). */
export async function executeHttpSkill({ url, method = "GET", body = null, headers = {} }, { timeoutMs = 10_000 } = {}) {
  if (!isSafePublicUrl(url)) {
    return { ok: false, error: "URL must be a public http(s) address." };
  }
  try {
    const res = await fetch(url, {
      method,
      redirect: "error",
      signal: AbortSignal.timeout(timeoutMs),
      headers: {
        "Content-Type": "application/json",
        "User-Agent": "jarvis-x-skill",
        ...Object.fromEntries(Object.entries(headers || {}).filter(([k]) => !/authorization|cookie/i.test(k)))
      },
      body: body && method !== "GET" ? JSON.stringify(body) : undefined
    });
    const text = await res.text();
    let parsed = null;
    try {
      parsed = JSON.parse(text);
    } catch {
      parsed = text.slice(0, 2000);
    }
    return { ok: res.ok, status: res.status, body: parsed };
  } catch (err) {
    return { ok: false, error: String(err?.message || err).slice(0, 300) };
  }
}

/**
 * Skill dispatch. OAuth/local skills abhi "connect" return karti hain —
 * Phase 5 me real connectors ayenge. HTTP skill chalti hai.
 */
export async function executeSkill(store, { skill, arguments: args = {} }) {
  const manifest = typeof skill === "string" ? getSkillManifest(skill) : skill;
  if (!manifest) return { ok: false, error: `Unknown skill "${skill}".` };

  if (manifest.kind === "webhook") {
    return executeHttpSkill(args);
  }
  if (manifest.kind === "oauth") {
    const row = store?.getSkill ? await store.getSkill(manifest.id) : null;
    if (!row?.connected) {
      return { ok: false, error: `${manifest.name} is not connected yet.`, needsConnection: true };
    }
    return { ok: false, error: `${manifest.name} connector base me enabled nahi hai (Phase 5).` };
  }
  // local skills (whatsapp) — device executor ke paas jaati hain; brain sirf acknowledge karta hai.
  return { ok: false, error: `${manifest.name} device-side skill hai; Seedha action bhejo.` };
}

export async function registerSkill(store, manifest) {
  const clean = {
    id: String(manifest.id || "").trim().slice(0, 60),
    name: String(manifest.name || "").trim().slice(0, 120),
    description: String(manifest.description || "").trim().slice(0, 500),
    kind: ["oauth", "webhook", "local"].includes(manifest.kind) ? manifest.kind : "webhook",
    scopes: Array.isArray(manifest.scopes) ? manifest.scopes.slice(0, 10) : [],
    risk: ["safe", "sensitive"].includes(manifest.risk) ? manifest.risk : "sensitive",
    enabled: manifest.enabled !== false,
    connected: Boolean(manifest.connected),
    parameters: manifest.parameters || null
  };
  if (!clean.id) throw Object.assign(new Error("Skill id is required."), { status: 400 });
  return store.createSkill(clean);
}
