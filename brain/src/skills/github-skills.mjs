/**
 * GitHub skills — so Marcus can do from the phone what a coding agent does in a
 * terminal: look at the repo, read CI, merge a PR, start a build, open a PR.
 *
 * Rules that are not negotiable:
 *  - Only repositories listed in GITHUB_ALLOWED_REPOS are ever touched.
 *  - Reads work without a token on a public repo; writes need GITHUB_TOKEN.
 *  - Every write asks for a spoken "haan" first and expires after two minutes.
 *  - The token is never echoed, logged or returned in a summary.
 *  - No force-push, no branch delete, no file deletion: those are not tools here.
 */
const DEFAULT_REPO = "mr-saifali/Jarvis";
const CONFIRM_TTL_MS = 120_000;
const WORKFLOW_FILE = "build-apk.yml";

const pendingWrites = new Map();

export function githubConfig(env = process.env) {
  const repos = String(env.GITHUB_ALLOWED_REPOS || DEFAULT_REPO)
    .split(",")
    .map((value) => value.trim())
    .filter(Boolean);
  // One GitHub account can only touch its own repos, so every owner gets its own
  // token: GITHUB_TOKEN_SAIFALI369 for that account, GITHUB_TOKEN as the default.
  const ownerTokens = {};
  for (const [key, value] of Object.entries(env)) {
    const match = key.match(/^GITHUB_TOKEN_([A-Z0-9_]+)$/);
    if (match && value) ownerTokens[match[1].replace(/_/g, "-").toLowerCase()] = String(value).trim();
  }
  return { token: String(env.GITHUB_TOKEN || "").trim(), ownerTokens, repos };
}

/** The token that actually owns [repo]; the default token is the fallback. */
export function tokenForRepo(config, repo) {
  const owner = String(repo || "").split("/")[0].toLowerCase();
  const tokens = config.ownerTokens || {};
  return (
    tokens[owner] ||
    tokens[owner.replace(/-/g, "")] ||
    Object.entries(tokens).find(([key]) => key.replace(/-/g, "") === owner.replace(/-/g, ""))?.[1] ||
    config.token ||
    ""
  );
}

export function isGithubCommand(text, repos = []) {
  const value = String(text || "").toLowerCase();
  if (!value) return false;
  // Naming an allowed repo ("digimen ke branches") is enough on its own.
  if (repos.some((repo) => value.includes(String(repo).split("/")[1].toLowerCase()))) return true;
  return (
    /\bci\b/.test(value) ||
    /\bgithub\b/.test(value) ||
    /\brepos?(?:itory)?\b/.test(value) ||
    /\bpull request\b/.test(value) ||
    /\bprs?\b/.test(value) ||
    /\bpr\s*#?\d/.test(value) ||
    /\bmerge\s+(?:pr|pull)\b/.test(value) ||
    /\b(?:apk|release)\b/.test(value) ||
    /\bbranch(?:es)?\b/.test(value) ||
    /\bissues?\b/.test(value) ||
    /\bcommits?\b/.test(value) ||
    /\bclose\s+(?:pr|pull)\b/.test(value) ||
    /\blogs?\b/.test(value) ||
    /\b(?:search|grep)\b/.test(value)
  );
}

function pickRepo(text, config) {
  const raw = String(text || "");
  // "docs/test.md" is a file path, not an owner/repo pair.
  const looksLikeFilePath = /(?:=>|::|\bfile\b|\bupdate\b|\bpath\b)/i.test(raw);
  const match = looksLikeFilePath ? null : raw.match(/\b([\w.-]+)\/([\w.-]+)\b/);
  if (match) {
    const candidate = `${match[1]}/${match[2]}`.toLowerCase();
    const allowed = config.repos.find((repo) => repo.toLowerCase() === candidate);
    if (!allowed) return { error: `Repo ${match[1]}/${match[2]} allowlist me nahi hai.` };
    return { repo: allowed };
  }
  // No owner/repo typed: pick the allowed repo the message names ("digimen").
  const named = config.repos.find((repo) => {
    const name = repo.split("/")[1].toLowerCase();
    return raw.toLowerCase().includes(name);
  });
  return { repo: named || config.repos[0] };
}

function headers(config) {
  const base = {
    Accept: "application/vnd.github+json",
    "X-GitHub-Api-Version": "2022-11-28",
    "User-Agent": "marcus-brain"
  };
  return config.token ? { ...base, Authorization: `Bearer ${config.token}` } : base;
}

async function api(config, path, { method = "GET", body = null, fetchImpl = fetch } = {}) {
  const response = await fetchImpl(`https://api.github.com${path}`, {
    method,
    headers: { ...headers(config), ...(body ? { "Content-Type": "application/json" } : {}) },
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
    const message = data?.message || `GitHub ${method} ${path} failed (${response.status})`;
    const error = new Error(
      response.status === 401 || response.status === 403
        ? `GitHub token galat ya bina permission ka hai. (${response.status})`
        : message
    );
    error.status = response.status;
    throw error;
  }
  return data;
}

const short = (value, max = 300) => String(value ?? "").replace(/\s+/g, " ").trim().slice(0, max);

// ---------------------------------------------------------------- read intents

async function ciStatus(config, repo, fetchImpl) {
  const runs = await api(config, `/repos/${repo}/actions/runs?per_page=3`, { fetchImpl });
  const items = Array.isArray(runs?.workflow_runs) ? runs.workflow_runs : [];
  if (!items.length) return "Abhi koi workflow run nahi mila.";
  const lines = items.map((run) => {
    const state = run.status === "completed" ? (run.conclusion || "completed") : run.status;
    return `${run.name || run.workflow_id} · ${run.head_branch} · ${state} · ${run.head_sha?.slice(0, 7)}`;
  });
  return `CI (${repo}):\n${lines.join("\n")}`;
}

async function pullRequest(config, repo, number, fetchImpl) {
  const pr = await api(config, `/repos/${repo}/pulls/${number}`, { fetchImpl });
  let checks = "";
  try {
    const runs = await api(config, `/repos/${repo}/commits/${pr.head.sha}/check-runs?per_page=20`, { fetchImpl });
    const list = Array.isArray(runs?.check_runs) ? runs.check_runs : [];
    if (list.length) {
      checks = `\nChecks: ${list.map((item) => `${item.name}=${item.conclusion || item.status}`).join(", ")}`;
    }
  } catch {
    checks = "";
  }
  return `PR #${pr.number}: ${pr.title}\nstate=${pr.state}${pr.merged_at ? " (merged)" : ""} · ${pr.head.ref} → ${pr.base.ref} · mergeable=${pr.mergeable}${checks}`;
}

async function listPrs(config, repo, fetchImpl) {
  const prs = await api(config, `/repos/${repo}/pulls?state=open&per_page=10`, { fetchImpl });
  if (!Array.isArray(prs) || !prs.length) return "Koi open PR nahi hai.";
  return `Open PRs (${repo}):\n${prs.map((pr) => `#${pr.number} ${short(pr.title, 80)} (${pr.head.ref})`).join("\n")}`;
}

async function latestRelease(config, repo, fetchImpl) {
  const release = await api(config, `/repos/${repo}/releases/tags/latest`, { fetchImpl });
  const apk = (release.assets || []).find((asset) => asset.name === "jarvis-agent.apk");
  const versioned = (release.assets || [])
    .filter((asset) => /jarvis-agent-\d+\.\d+\.\d+\.apk$/.test(asset.name))
    .map((asset) => asset.name)
    .sort()
    .pop();
  return [
    `Latest release: ${versioned || apk?.name || release.tag_name}`,
    apk ? `${Math.round(apk.size / 1024)} KB · ${apk.browser_download_url}` : "APK asset nahi mila"
  ].join("\n");
}

async function readFile(config, repo, filePath, fetchImpl) {
  const data = await api(config, `/repos/${repo}/contents/${encodeURI(filePath)}`, { fetchImpl });
  if (Array.isArray(data)) return `${filePath} ek folder hai.`;
  const content = Buffer.from(data.content || "", "base64").toString("utf8");
  const trimmed = content.length > 1200 ? `${content.slice(0, 1200)}\n…(${content.length} chars)` : content;
  return `${repo}/${filePath}\n${trimmed}`;
}

async function listBranches(config, repo, fetchImpl) {
  const branches = await api(config, `/repos/${repo}/branches?per_page=10`, { fetchImpl });
  if (!Array.isArray(branches) || !branches.length) return "Koi branch nahi mili.";
  return `Branches (${repo}):\n${branches.map((b) => `${b.name} · ${b.commit.sha.slice(0, 7)}`).join("\n")}`;
}

async function listIssues(config, repo, fetchImpl) {
  const issues = await api(config, `/repos/${repo}/issues?state=open&per_page=10`, { fetchImpl });
  const real = (Array.isArray(issues) ? issues : []).filter((item) => !item.pull_request);
  if (!real.length) return "Koi open issue nahi hai.";
  return `Open issues (${repo}):\n${real.map((i) => `#${i.number} ${short(i.title, 80)}`).join("\n")}`;
}

async function listCommits(config, repo, fetchImpl) {
  const commits = await api(config, `/repos/${repo}/commits?sha=main&per_page=5`, { fetchImpl });
  if (!Array.isArray(commits) || !commits.length) return "Koi commit nahi mila.";
  return `Last commits (main):\n${commits
    .map((c) => `${c.sha.slice(0, 7)} ${short(c.commit.message.split("\n")[0], 70)}`)
    .join("\n")}`;
}

async function runInfo(config, repo, runId, fetchImpl) {
  const [run, jobs] = await Promise.all([
    api(config, `/repos/${repo}/actions/runs/${runId}`, { fetchImpl }),
    api(config, `/repos/${repo}/actions/runs/${runId}/jobs`, { fetchImpl }).catch(() => null)
  ]);
  const list = (jobs?.jobs || []).map((job) => `${job.name}=${job.conclusion || job.status}`).join(", ");
  return `Run ${runId}: ${run.name || run.workflow_id} · ${run.head_branch} · ${run.conclusion || run.status}${list ? `\n${list}` : ""}`;
}

/** Why a run failed: the failing check's annotations, trimmed to real errors. */
async function failureOf(config, repo, runId, fetchImpl) {
  const run = await api(config, `/repos/${repo}/actions/runs/${runId}`, { fetchImpl });
  const sha = run?.head_sha;
  if (!sha) return `Run ${runId} ka sha nahi mila.`;
  const checks = await api(config, `/repos/${repo}/commits/${sha}/check-runs?per_page=30`, { fetchImpl });
  const failing = (checks?.check_runs || []).filter((check) => check.conclusion === "failure");
  if (!failing.length) return `Run ${runId} me koi failing check nahi mila (${run.conclusion || run.status}).`;
  const lines = [];
  for (const check of failing.slice(0, 2)) {
    lines.push(`${check.name}: failed`);
    try {
      const annotations = await api(config, `/repos/${repo}/check-runs/${check.id}/annotations`, { fetchImpl });
      for (const note of (annotations || []).slice(0, 4)) {
        lines.push(`  ${short(note.message, 160)}`);
      }
    } catch {
      lines.push("  (annotations nahi mili)");
    }
  }
  return `Run ${runId} failure:\n${lines.join("\n")}`;
}

async function codeSearch(config, repo, query, fetchImpl) {
  if (!config.token) return "Code search ke liye GITHUB_TOKEN chahiye.";
  const data = await api(config, `/search/code?q=${encodeURIComponent(`${query} repo:${repo}`)}&per_page=8`, { fetchImpl });
  const items = data?.items || [];
  if (!items.length) return `"${short(query, 40)}" kisi file me nahi mila.`;
  return `"${short(query, 40)}" mila:\n${items.map((item) => item.path).join("\n")}`;
}

// --------------------------------------------------------------- write intents

async function mergePr(config, repo, number, fetchImpl) {
  const result = await api(config, `/repos/${repo}/pulls/${number}/merge`, {
    method: "PUT",
    body: { merge_method: "merge" },
    fetchImpl
  });
  return result?.merged
    ? `PR #${number} merge ho gaya (${result.sha?.slice(0, 7)}).`
    : `Merge nahi hua: ${result?.message || "unknown"}`;
}

async function runWorkflow(config, repo, workflow = WORKFLOW_FILE, ref = "main", fetchImpl) {
  await api(config, `/repos/${repo}/actions/workflows/${workflow}/dispatches`, {
    method: "POST",
    body: { ref },
    fetchImpl
  });
  return `Workflow ${workflow} start kar diya (${ref}). Run aane me ~20 second lagte hain.`;
}

async function openPr(config, repo, { head, base = "main", title, body = "" }, fetchImpl) {
  const pr = await api(config, `/repos/${repo}/pulls`, {
    method: "POST",
    body: { head, base, title: title || head, body },
    fetchImpl
  });
  return `PR #${pr.number} khul gaya: ${pr.html_url}`;
}

async function closePr(config, repo, number, fetchImpl) {
  const pr = await api(config, `/repos/${repo}/pulls/${number}`, {
    method: "PATCH",
    body: { state: "closed" },
    fetchImpl
  });
  return `PR #${pr.number} close kar diya (${pr.state}).`;
}

async function cancelRun(config, repo, runId, fetchImpl) {
  await api(config, `/repos/${repo}/actions/runs/${runId}/cancel`, { method: "POST", fetchImpl });
  return `Run ${runId} cancel kar diya.`;
}

async function createIssue(config, repo, title, body, fetchImpl) {
  const issue = await api(config, `/repos/${repo}/issues`, {
    method: "POST",
    body: { title, body },
    fetchImpl
  });
  return `Issue #${issue.number} ban gaya: ${issue.html_url}`;
}

/** Commits new file content on a fresh branch and opens a PR for review. */
async function updateFile(config, repo, { path, content, message }, fetchImpl) {
  const base = await api(config, `/repos/${repo}/git/ref/heads/main`, { fetchImpl });
  const branch = `marcus/${Date.now().toString(36)}`;
  await api(config, `/repos/${repo}/git/refs`, {
    method: "POST",
    body: { ref: `refs/heads/${branch}`, sha: base.object.sha },
    fetchImpl
  });
  let sha = null;
  try {
    const existing = await api(config, `/repos/${repo}/contents/${encodeURI(path)}?ref=${branch}`, { fetchImpl });
    if (!Array.isArray(existing)) sha = existing.sha;
  } catch {
    sha = null;
  }
  await api(config, `/repos/${repo}/contents/${encodeURI(path)}`, {
    method: "PUT",
    body: {
      message: message || `marcus: update ${path}`,
      content: Buffer.from(content, "utf8").toString("base64"),
      branch,
      ...(sha ? { sha } : {})
    },
    fetchImpl
  });
  const pr = await api(config, `/repos/${repo}/pulls`, {
    method: "POST",
    body: { head: branch, base: "main", title: message || `Update ${path}`, body: `Marcus ne ${path} update kiya.` },
    fetchImpl
  });
  return `Branch ${branch} pe commit + PR #${pr.number}: ${pr.html_url}`;
}

// ------------------------------------------------------------ intent handling

function writeNeedsToken(config) {
  return !config.token ? "Write ke liye GITHUB_TOKEN chahiye (Vercel env me daalein)." : null;
}

async function askToConfirm(label, text, run) {
  pendingWrites.set("default", { label, run, at: Date.now() });
  return `${text}\nPakka? "haan" likhiye (2 minute me).`;
}

export function clearPendingGithubWrite() {
  pendingWrites.clear();
}

export function pendingGithubWrite(now = Date.now()) {
  const entry = pendingWrites.get("default");
  if (!entry) return null;
  if (now - entry.at > CONFIRM_TTL_MS) {
    pendingWrites.delete("default");
    return null;
  }
  return entry;
}

/**
 * Deterministic GitHub handling. Returns {summary} when it handled the message,
 * or null so the normal (model) path can take over.
 */
export async function runGithubSkill(text, { env = process.env, fetchImpl = fetch, now = Date.now() } = {}) {
  const message = String(text || "").trim();
  if (!message) return null;
  const lower = message.toLowerCase();

  // Confirmation of a pending write comes first: "haan" carries no project words.
  if (/^(?:haan|han|haa|yes|yep|ok|okay|karo|kar do|confirm)\b/.test(lower)) {
    const pending = pendingGithubWrite(now);
    if (!pending) return null;
    pendingWrites.delete("default");
    const summary = await pending.run();
    return { kind: "skill", skill: "github", summary, status: "answered", ok: true };
  }
  if (/^(?:nahi|no|cancel|rehne do|chhodo)\b/.test(lower)) {
    if (pendingGithubWrite(now)) {
      pendingWrites.clear();
      return { kind: "skill", skill: "github", summary: "Theek hai, cancel kar diya.", status: "answered", ok: true };
    }
  }

  const config = githubConfig(env);
  if (!isGithubCommand(message, config.repos)) return null;

  const repoPick = pickRepo(message, config);
  if (repoPick.error) {
    return { kind: "skill", skill: "github", summary: repoPick.error, status: "failed", ok: false };
  }
  const repo = repoPick.repo;
  config.token = tokenForRepo(config, repo);
  const prNumber = message.match(/\b(?:pr|pull\s*request|pull)\s*#?\s*(\d{1,5})\b/i)?.[1];

  try {
    // ---- writes (need a token + a confirmation) ----
    const runId = message.match(/\brun\s*#?\s*(\d{3,})\b/i)?.[1];
    if (/\bcancel\b/i.test(lower) && runId) {
      const missing = writeNeedsToken(config);
      if (missing) return { kind: "skill", skill: "github", summary: missing, status: "failed", ok: false };
      return {
        kind: "skill",
        skill: "github",
        summary: await askToConfirm(`cancel run ${runId}`, `Run ${runId} cancel kar dunga.`, () =>
          cancelRun(config, repo, runId, fetchImpl)
        ),
        status: "answered",
        ok: true
      };
    }
    if (/\bclose\b/i.test(lower) && prNumber) {
      const missing = writeNeedsToken(config);
      if (missing) return { kind: "skill", skill: "github", summary: missing, status: "failed", ok: false };
      return {
        kind: "skill",
        skill: "github",
        summary: await askToConfirm(`close pr ${prNumber}`, `PR #${prNumber} close kar dunga (merge nahi).`, () =>
          closePr(config, repo, Number(prNumber), fetchImpl)
        ),
        status: "answered",
        ok: true
      };
    }
    const issueMatch = message.match(/\b(?:create|open|banao|naya)\s+issue\s*[:,-]?\s*(.{3,120})$/i);
    if (issueMatch) {
      const missing = writeNeedsToken(config);
      if (missing) return { kind: "skill", skill: "github", summary: missing, status: "failed", ok: false };
      const title = issueMatch[1].trim();
      return {
        kind: "skill",
        skill: "github",
        summary: await askToConfirm(`issue ${title}`, `Issue banaunga: "${short(title, 80)}".`, () =>
          createIssue(config, repo, title, "Reported from Marcus on the phone.", fetchImpl)
        ),
        status: "answered",
        ok: true
      };
    }
    const updateMatch = message.match(/\b(?:update|change|badlo|edit)\s+(?:file\s+)?([\w./-]+\.[a-z]{1,5})\s*(?:=>|::|to)\s*([\s\S]{2,4000})$/i);
    if (updateMatch) {
      const missing = writeNeedsToken(config);
      if (missing) return { kind: "skill", skill: "github", summary: missing, status: "failed", ok: false };
      const path = updateMatch[1];
      const content = updateMatch[2].trim();
      return {
        kind: "skill",
        skill: "github",
        summary: await askToConfirm(
          `update ${path}`,
          `${path} ko naye content se commit karke PR kholunga (${content.length} chars).`,
          () => updateFile(config, repo, { path, content }, fetchImpl)
        ),
        status: "answered",
        ok: true
      };
    }
    if (/\bmerge\b/i.test(lower) && prNumber) {
      const missing = writeNeedsToken(config);
      if (missing) return { kind: "skill", skill: "github", summary: missing, status: "failed", ok: false };
      return {
        kind: "skill",
        skill: "github",
        summary: await askToConfirm(
          `merge #${prNumber}`,
          `PR #${prNumber} (${repo}) ko main me merge karunga.`,
          () => mergePr(config, repo, Number(prNumber), fetchImpl)
        ),
        status: "answered",
        ok: true
      };
    }
    if (/\b(?:build apk|apk banao|apk ban(a|ao)|workflow chalao|workflow run|build chalao|deploy)\b/i.test(lower)) {
      const missing = writeNeedsToken(config);
      if (missing) return { kind: "skill", skill: "github", summary: missing, status: "failed", ok: false };
      return {
        kind: "skill",
        skill: "github",
        summary: await askToConfirm(
          "run build",
          `${repo} pe ${WORKFLOW_FILE} (APK build) chalaunga.`,
          () => runWorkflow(config, repo, WORKFLOW_FILE, "main", fetchImpl)
        ),
        status: "answered",
        ok: true
      };
    }
    const openPrMatch = message.match(/\b(?:open|create|banao|kholo)\s+(?:a\s+)?pr\b(?:\s+(?:from|for))?\s+(\S+)/i);
    if (openPrMatch) {
      const missing = writeNeedsToken(config);
      if (missing) return { kind: "skill", skill: "github", summary: missing, status: "failed", ok: false };
      const head = openPrMatch[1].replace(/[.,]$/, "");
      return {
        kind: "skill",
        skill: "github",
        summary: await askToConfirm(
          `open pr ${head}`,
          `${head} se main pe PR kholunga (${repo}).`,
          () => openPr(config, repo, { head }, fetchImpl)
        ),
        status: "answered",
        ok: true
      };
    }

    // ---- reads ----
    if (prNumber) {
      return { kind: "skill", skill: "github", summary: await pullRequest(config, repo, Number(prNumber), fetchImpl), status: "answered", ok: true };
    }
    if (/\b(?:lates?t|new)\s+(?:apk|release|build)\b|\bapk\b|\brelease\b/i.test(lower)) {
      return { kind: "skill", skill: "github", summary: await latestRelease(config, repo, fetchImpl), status: "answered", ok: true };
    }
    const fileMatch = message.match(/\b(?:file|code|read)\s+([\w./-]+\.[a-z]{1,5})\b/i);
    if (fileMatch) {
      return { kind: "skill", skill: "github", summary: await readFile(config, repo, fileMatch[1], fetchImpl), status: "answered", ok: true };
    }
    if (runId && /\b(?:log|logs|error|fail|failed|failure|why|kyun|kya hua)\b/i.test(lower)) {
      return { kind: "skill", skill: "github", summary: await failureOf(config, repo, runId, fetchImpl), status: "answered", ok: true };
    }
    if (runId) {
      return { kind: "skill", skill: "github", summary: await runInfo(config, repo, runId, fetchImpl), status: "answered", ok: true };
    }
    const searchMatch = message.match(/\b(?:search|grep|dhoondo?|kahan)\b[^:]*?\b(?:code|repo|file|files)?\s*(?:me|for|:)?\s*["']?([\w./ -]{2,60})["']?$/i);
    if (searchMatch && /\b(?:search|grep|dhoondo?|kahan)\b/i.test(lower)) {
      if (!config.token) {
        return { kind: "skill", skill: "github", summary: "Code search ke liye GITHUB_TOKEN chahiye.", status: "failed", ok: false };
      }
      return { kind: "skill", skill: "github", summary: await codeSearch(config, repo, searchMatch[1].trim(), fetchImpl), status: "answered", ok: true };
    }
    if (/\bbranch(?:es)?\b/i.test(lower)) {
      return { kind: "skill", skill: "github", summary: await listBranches(config, repo, fetchImpl), status: "answered", ok: true };
    }
    if (/\bissues?\b/i.test(lower)) {
      return { kind: "skill", skill: "github", summary: await listIssues(config, repo, fetchImpl), status: "answered", ok: true };
    }
    if (/\bcommits?\b/i.test(lower)) {
      return { kind: "skill", skill: "github", summary: await listCommits(config, repo, fetchImpl), status: "answered", ok: true };
    }
    if (/\b(?:prs|pull requests?)\b/i.test(lower)) {
      return { kind: "skill", skill: "github", summary: await listPrs(config, repo, fetchImpl), status: "answered", ok: true };
    }
    if (/\b(?:ci|checks?|build|workflow|runs?|status)\b/i.test(lower)) {
      return { kind: "skill", skill: "github", summary: await ciStatus(config, repo, fetchImpl), status: "answered", ok: true };
    }
    return null;
  } catch (error) {
    return {
      kind: "skill",
      skill: "github",
      summary: `GitHub: ${short(error?.message || String(error))}`,
      status: "failed",
      ok: false
    };
  }
}
