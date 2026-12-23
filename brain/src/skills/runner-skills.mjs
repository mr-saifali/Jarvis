/**
 * Runner skills — the free way for Marcus to compile and test code, because a
 * Vercel function cannot run npm/Gradle itself.
 *
 *  - `sandbox me <command> chalao` → dispatches .github/workflows/marcus-run.yml
 *    on GitHub's free Ubuntu runner (real internet, Node 22, JDK available via
 *    the same runner image) and reports the tail of the log.
 *  - `test chalao` → dispatches build-apk.yml (brain tests + APK compile).
 *  - `image banao <prompt>` → free image URL (pollinations.ai, no API key).
 *
 * Everything here needs GITHUB_TOKEN with Actions: write. Confirmations use the
 * same "haan" protocol as every other write.
 */
const API = "https://api.github.com";
const DEFAULT_REPO = "mr-saifali/Jarvis";
const CONFIRM_TTL_MS = 120_000;

const pending = new Map();
const short = (value, max = 400) => String(value ?? "").replace(/\s+/g, " ").trim().slice(0, max);

export function clearPendingRunner() {
  pending.clear();
}

function token(env, repo) {
  const owner = String(repo.split("/")[0]).replace(/-/g, "").toUpperCase();
  return String(env[`GITHUB_TOKEN_${owner}`] || env.GITHUB_TOKEN || "").trim();
}

function repos(env) {
  return String(env.GITHUB_ALLOWED_REPOS || DEFAULT_REPO)
    .split(",")
    .map((value) => value.trim())
    .filter(Boolean);
}

function pickRepo(text, env) {
  const list = repos(env);
  const named = list.find((repo) => String(text).toLowerCase().includes(repo.split("/")[1].toLowerCase()));
  return named || list[0];
}

async function call(env, repo, path, { method = "GET", body = null, fetchImpl = fetch, raw = false } = {}) {
  const response = await fetchImpl(`${API}${path}`, {
    method,
    headers: {
      Accept: "application/vnd.github+json",
      "X-GitHub-Api-Version": "2022-11-28",
      "User-Agent": "marcus-brain",
      Authorization: `Bearer ${token(env, repo)}`,
      ...(body ? { "Content-Type": "application/json" } : {})
    },
    ...(body ? { body: JSON.stringify(body) } : {})
  });
  if (!response.ok) {
    const text = await response.text();
    throw new Error(
      response.status === 401 || response.status === 403
        ? `GitHub token me Actions: write permission nahi (${response.status}).`
        : short(text, 160) || `GitHub ${method} ${path} failed (${response.status})`
    );
  }
  if (raw) return response.text();
  const text = await response.text();
  try {
    return text ? JSON.parse(text) : null;
  } catch {
    return null;
  }
}

async function dispatch(env, repo, workflow, inputs, fetchImpl) {
  if (!token(env, repo)) throw new Error("Is ke liye GITHUB_TOKEN (Actions: write) chahiye.");
  await call(env, repo, `/repos/${repo}/actions/workflows/${workflow}/dispatches`, {
    method: "POST",
    body: { ref: "main", inputs },
    fetchImpl
  });
  return true;
}

async function latestRun(env, repo, workflow, fetchImpl) {
  const data = await call(env, repo, `/repos/${repo}/actions/runs?per_page=10`, { fetchImpl });
  const runs = (data?.workflow_runs || []).filter((run) => (run.name || "").toLowerCase().includes(workflow));
  return runs[0] || null;
}

async function runReport(env, repo, runId, fetchImpl) {
  const run = await call(env, repo, `/repos/${repo}/actions/runs/${runId}`, { fetchImpl });
  const jobs = await call(env, repo, `/repos/${repo}/actions/runs/${runId}/jobs`, { fetchImpl }).catch(() => null);
  const jobList = jobs?.jobs || [];
  const lines = [`Run ${runId}: ${run.name} · ${run.conclusion || run.status}`];
  for (const job of jobList) lines.push(`  ${job.name} = ${job.conclusion || job.status}`);
  const done = run.status === "completed";
  if (done) {
    const tail = await call(env, repo, `/repos/${repo}/actions/runs/${runId}/logs`, { fetchImpl, raw: true })
      .catch(() => "");
    const important = String(tail)
      .split("\n")
      .filter((line) => /error|fail|✖|not ok|Error:|e: /i.test(line))
      .slice(-6)
      .map((line) => short(line, 200));
    if (important.length) lines.push(`Errors:\n${important.join("\n")}`);
  }
  return lines.join("\n");
}

function confirm(label, text, run) {
  pending.set("default", { label, run, at: Date.now() });
  return `${text}\nPakka? "haan" likhiye (2 minute me).`;
}

export async function runRunnerSkill(text, { env = process.env, fetchImpl = fetch, now = Date.now() } = {}) {
  const message = String(text || "").trim();
  if (!message) return null;
  const lower = message.toLowerCase();

  const answer = (summary, ok = true) => ({ kind: "skill", skill: "runner", summary, status: ok ? "answered" : "failed", ok });

  if (/^(?:haan|han|haa|yes|yep|ok|okay|karo|kar do|confirm)\b/.test(lower)) {
    const entry = pending.get("default");
    if (!entry || now - entry.at > CONFIRM_TTL_MS) return null;
    pending.delete("default");
    try {
      return answer(await entry.run());
    } catch (error) {
      return answer(short(error?.message || error), false);
    }
  }
  if (/^(?:nahi|no|cancel|rehne do|chhodo)\b/.test(lower) && pending.has("default")) {
    pending.clear();
    return answer("Theek hai, cancel kar diya.");
  }

  const repo = pickRepo(message, env);

  // Free image generation (no key, no quota).
  // The verb is mandatory: "click a photo from back camera" is a device action,
  // not image generation.
  const imageMatch = message.match(
    /\b(?:image|photo|pic|tasveer|chitra)\s+(?:banao|bana do|generate karo|generate)\s*[:,-]?\s*(.{3,300})$/i
  ) || message.match(/\b(?:generate|banao)\s+(?:an?\s+)?(?:image|photo|pic)\s+(?:of\s+)?(.{3,300})$/i);
  if (imageMatch) {
    const prompt = imageMatch[1].trim().replace(/^(?:of|ka|ki)\s+/i, "");
    const url = `https://image.pollinations.ai/prompt/${encodeURIComponent(prompt)}?width=1024&height=1024&nologo=true`;
    return answer(`Image ready: ${url}`);
  }

  const runId = message.match(/\brun\s*#?\s*(\d{4,})\b/i)?.[1];
  // "sandbox run 999 result" is a report request, not a new command to run.
  if (runId && /\b(?:result|status|report|hua|kaisa|kaise|output)\b/i.test(lower)) {
    try {
      return answer(await runReport(env, repo, runId, fetchImpl));
    } catch (error) {
      return answer(short(error?.message || error), false);
    }
  }
  const sandboxMatch = message.match(/\bsandbox\b[^:]*?(?:me|pe|in)?\s*(?:chalao|run|execute)?\s*[:,-]?\s*(.{2,400})$/i);

  if (sandboxMatch && /\b(?:chalao|run|execute|karo)\b/i.test(lower)) {
    const command = sandboxMatch[1].trim().replace(/^(?:ye|yeh)\s+/i, "");
    if (!token(env, repo)) return answer("Sandbox ke liye GITHUB_TOKEN (Actions: write) chahiye.", false);
    return answer(
      confirm(
        "sandbox",
        `GitHub runner pe \`${short(command, 120)}\` chalaunga (free Ubuntu VM, internet on).`,
        async () => {
          await dispatch(env, repo, "marcus-run.yml", { command }, fetchImpl);
          return `Sandbox start: "${short(command, 80)}". ~20s me "sandbox result" bolke output le lijiye.`;
        }
      )
    );
  }

  if (/\bsandbox\b/.test(lower) || /\btest\b|\bverify\b|\bcompile\b/.test(lower)) {
    if (runId) {
      try {
        return answer(await runReport(env, repo, runId, fetchImpl));
      } catch (error) {
        return answer(short(error?.message || error), false);
      }
    }
    if (/\bstatus\b|\bresult\b|\bhua\b|\bkaisa\b/.test(lower)) {
      const run = await latestRun(env, repo, /\bsandbox\b/.test(lower) ? "marcus sandbox" : "build marcus", fetchImpl).catch(() => null);
      if (!run) return answer("Koi run nahi mila. Pehle 'sandbox me <command> chalao' ya 'test chalao' boliye.", false);
      try {
        return answer(await runReport(env, repo, run.id, fetchImpl));
      } catch (error) {
        return answer(short(error?.message || error), false);
      }
    }
    if (/\btest\b|\bverify\b|\bcompile\b/.test(lower) && /\bchalao|run|karo\b/i.test(lower)) {
      if (!token(env, repo)) return answer("Test chalane ke liye GITHUB_TOKEN (Actions: write) chahiye.", false);
      return answer(
        confirm("test", `${repo} pe build-apk.yml chalaunga (brain tests + APK compile).`, async () => {
          await dispatch(env, repo, "build-apk.yml", {}, fetchImpl);
          return "Test start: ~2 min. 'test result' bolke green/red dekh lijiye.";
        })
      );
    }
  }
  return null;
}
