/**
 * Voice-driven GitHub dev agent (server-side).
 *
 * The token NEVER comes from the phone: only `JARVIS_GITHUB_TOKEN` (or its
 * Vercel UI alias `GITHUB_TOKEN`) on the Brain server is accepted.
 * Every write is allow-listed (one configured repo, bounded
 * text files, branch prefix, no force-push, explicit confirmation) and merges
 * additionally require green CI checks. Pure validation helpers are exported
 * for deterministic tests with an injected fetch.
 */
const ALLOWED_EXT = new Set([
  ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", ".kt", ".kts", ".java",
  ".py", ".go", ".rs", ".json", ".md", ".txt", ".yml", ".yaml", ".toml", ".css", ".html"
]);
const DENIED_SEGMENTS = new Set([".git", "node_modules", ".venv", "venv", "build", "dist", ".gradle", "__pycache__"]);
const DENIED_FILES = new Set([".env", ".npmrc", ".netrc", "id_rsa", "id_ed25519", "credentials", "secrets.json"]);
const SECRET_NAME = /(?:^|\.)(?:env|pem|key|p12|pfx|jks|keystore)(?:\.|$)/i;
const PRIVATE_KEY = /-----BEGIN (?:RSA |EC |OPENSSH |PGP )?PRIVATE KEY-----/;

export const GITHUB_PUSH_CONFIRMATION = "GITHUB_PUSH";
export const GITHUB_MERGE_CONFIRMATION = "GITHUB_MERGE";
export const GITHUB_LIMITS = Object.freeze({
  maxFiles: 8,
  maxFileBytes: 60_000,
  maxTotalBytes: 180_000,
  maxBranchChars: 80,
  maxCommitChars: 200
});

export function githubProblem(code, message, status = 400) {
  const error = new Error(message);
  error.code = code;
  error.status = status;
  return error;
}

export function configuredRepo(env = process.env) {
  return String(env.JARVIS_GITHUB_REPO || "mr-saifali/Jarvis").trim();
}

/** Server-side token; JARVIS_GITHUB_TOKEN wins, GITHUB_TOKEN is the Vercel UI alias. */
export function githubToken(env = process.env) {
  return String(env.JARVIS_GITHUB_TOKEN || env.GITHUB_TOKEN || "").trim();
}

export function githubStatus(env = process.env) {
  const token = githubToken(env);
  return {
    ok: true,
    configured: Boolean(token),
    repo: configuredRepo(env),
    branchPrefix: String(env.JARVIS_GITHUB_BRANCH_PREFIX || "arena/marcus-"),
    tokenPresent: Boolean(token),
    setupHint: token ? null : "Set JARVIS_GITHUB_TOKEN (or GITHUB_TOKEN) as a server-side Vercel environment variable (never sent from the phone).",
    safety: "Explicit phone Allow for push/PR/merge, one configured repo only, no force-push, green CI required before merge."
  };
}

export function validateBranch(branch, env = process.env) {
  const value = String(branch || "").trim();
  const prefix = String(env.JARVIS_GITHUB_BRANCH_PREFIX || "arena/marcus-");
  if (!value || value.length > GITHUB_LIMITS.maxBranchChars) {
    throw githubProblem("INVALID_BRANCH", "Use a branch name up to 80 characters.");
  }
  if (value === "main" || value === "master" || value.includes("..") || /\s/.test(value) || !/^[A-Za-z0-9._/-]+$/.test(value)) {
    throw githubProblem("INVALID_BRANCH", "Unsafe branch name. Use letters, numbers, dots, dashes and slashes only.");
  }
  if (!value.startsWith(prefix)) {
    throw githubProblem("BRANCH_PREFIX_REQUIRED", `Branch must start with "${prefix}".`);
  }
  return value;
}

export function validateFiles(files) {
  if (!Array.isArray(files) || files.length === 0 || files.length > GITHUB_LIMITS.maxFiles) {
    throw githubProblem("INVALID_FILES", `Provide 1-${GITHUB_LIMITS.maxFiles} files to commit.`);
  }
  let total = 0;
  const clean = [];
  for (const f of files) {
    const path = String(f?.path || "").trim().replace(/^\/+/, "");
    const content = String(f?.content ?? "");
    if (!path || path.length > 240 || path.includes("\\") || path.includes("\u0000")) {
      throw githubProblem("INVALID_FILE_PATH", "Use relative POSIX paths.");
    }
    const segments = path.split("/");
    if (segments.some((s) => !s || s === "." || s === ".." || DENIED_SEGMENTS.has(s) || DENIED_FILES.has(s) || SECRET_NAME.test(s))) {
      throw githubProblem("FILE_PATH_DENIED", `Repository path "${path.slice(0, 100)}" is excluded.`);
    }
    const ext = path.slice(path.lastIndexOf(".")).toLowerCase();
    if (!ALLOWED_EXT.has(ext)) {
      throw githubProblem("FILE_TYPE_DENIED", `Extension "${ext || "(none)"}" is not allowed.`);
    }
    const bytes = Buffer.byteLength(content, "utf8");
    if (bytes > GITHUB_LIMITS.maxFileBytes) {
      throw githubProblem("FILE_TOO_LARGE", `File "${path.slice(0, 100)}" exceeds ${GITHUB_LIMITS.maxFileBytes} bytes.`);
    }
    if (PRIVATE_KEY.test(content)) {
      throw githubProblem("SECRET_CONTENT_DENIED", "Private keys are never committed.");
    }
    total += bytes;
    clean.push({ path, content });
  }
  if (total > GITHUB_LIMITS.maxTotalBytes) {
    throw githubProblem("COMMIT_TOO_LARGE", `Commit exceeds ${GITHUB_LIMITS.maxTotalBytes} bytes.`);
  }
  return clean;
}

export function validateMergeGuard({ confirm, approval, pr, checks }) {
  if (confirm !== GITHUB_MERGE_CONFIRMATION || approval !== true) {
    throw githubProblem("APPROVAL_REQUIRED", "Explicit phone Allow (GITHUB_MERGE) is required before merging.");
  }
  if (!pr || typeof pr !== "object" || pr.draft === true) {
    throw githubProblem("PR_NOT_MERGEABLE", "Pull request is missing or still a draft.");
  }
  if (pr.mergeable !== true || (pr.mergeable_state && !["clean", "has_hooks", "unstable"].includes(pr.mergeable_state))) {
    throw githubProblem("PR_NOT_MERGEABLE", "GitHub reports this PR is not cleanly mergeable yet.");
  }
  const runs = Array.isArray(checks?.check_runs) ? checks.check_runs : [];
  if (runs.length === 0) {
    throw githubProblem("CI_NOT_REPORTED", "No CI check runs reported yet — merge refused until checks are green.");
  }
  const bad = runs.find((r) =>
    ["failure", "timed_out", "action_required", "cancelled", "stale"].includes(r.conclusion) ||
    ["queued", "in_progress", "waiting", "pending", "requested"].includes(r.status) ||
    (r.status === "completed" && r.conclusion !== "success" && r.conclusion !== "skipped" && r.conclusion !== "neutral")
  );
  if (bad) {
    throw githubProblem("CI_NOT_GREEN", `CI check "${String(bad.name || "unknown").slice(0, 60)}" is ${bad.conclusion || bad.status}; merge refused.`);
  }
  return true;
}

/**
 * @param {object} options
 *   env         server env (JARVIS_GITHUB_TOKEN, JARVIS_GITHUB_REPO, ...)
 *   fetchImpl   injectable fetch for tests
 *   now         clock
 */
export function createGithubAgent({ env = process.env, fetchImpl = globalThis.fetch, now = () => Date.now() } = {}) {
  const api = "https://api.github.com";
  let token = () => githubToken(env);
  let repo = () => configuredRepo(env);

  async function gh(path, { method = "GET", body, accept = "application/vnd.github+json" } = {}) {
    const t = token();
    if (!t) throw githubProblem("GITHUB_TOKEN_REQUIRED", "Brain server has no JARVIS_GITHUB_TOKEN or GITHUB_TOKEN configured; no GitHub write happened.", 503);
    const [owner, name] = repo().split("/");
    if (!owner || !name || owner.includes(" ") || name.includes(" ")) {
      throw githubProblem("INVALID_REPO", "JARVIS_GITHUB_REPO must be owner/repo.");
    }
    const res = await fetchImpl(`${api}/repos/${encodeURIComponent(owner)}/${encodeURIComponent(name)}${path}`, {
      method,
      headers: {
        Authorization: `Bearer ${t}`,
        Accept: accept,
        "Content-Type": "application/json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": "Marcus-Voice-Dev-Agent"
      },
      ...(body ? { body: JSON.stringify(body) } : {})
    });
    const text = await res.text();
    let data = {};
    try { data = text ? JSON.parse(text) : {}; } catch { data = { raw: text.slice(0, 300) }; }
    if (!res.ok) {
      const safe = String(data.message || `GitHub HTTP ${res.status}`).slice(0, 240);
      throw githubProblem("GITHUB_API_ERROR", safe, res.status >= 400 && res.status < 600 ? res.status : 502);
    }
    return data;
  }

  return {
    status: () => githubStatus(env),

    async defaultBranch() {
      const info = await gh("");
      return String(info.default_branch || "main");
    },

    /** Create a prefixed branch if missing, then commit the allowed files via Git Data API. */
    async commit({ confirm, approval, branch, message, files, base = "" }) {
      if (confirm !== GITHUB_PUSH_CONFIRMATION || approval !== true) {
        throw githubProblem("APPROVAL_REQUIRED", "Explicit phone Allow (GITHUB_PUSH) is required before any GitHub write.");
      }
      const cleanBranch = validateBranch(branch, env);
      const cleanFiles = validateFiles(files);
      const cleanMessage = String(message || "").trim().slice(0, GITHUB_LIMITS.maxCommitChars)
        || `Marcus voice change ${new Date(now()).toISOString().slice(0, 16)}`;
      const baseBranch = base || await this.defaultBranch();
      if (cleanBranch === baseBranch) {
        throw githubProblem("BASE_BRANCH_WRITE_DENIED", "Never commit directly to the base branch.");
      }
      let baseSha;
      try {
        const ref = await gh(`/git/ref/heads/${encodeURIComponent(baseBranch)}`);
        baseSha = ref.object?.sha;
      } catch {
        throw githubProblem("BASE_BRANCH_MISSING", `Base branch "${baseBranch}" not found.`);
      }
      if (!baseSha) throw githubProblem("BASE_BRANCH_MISSING", "Base branch has no commit SHA.");
      let parentSha = baseSha;
      let existed = true;
      try {
        const existing = await gh(`/git/ref/heads/${encodeURIComponent(cleanBranch)}`);
        parentSha = existing.object?.sha || baseSha;
      } catch {
        existed = false;
      }
      const tree = await gh("/git/trees", {
        method: "POST",
        body: {
          base_tree: parentSha,
          tree: cleanFiles.map((f) => ({ path: f.path, mode: "100644", type: "blob", content: f.content }))
        }
      });
      const commit = await gh("/git/commits", {
        method: "POST",
        body: { message: cleanMessage, tree: tree.sha, parents: [parentSha] }
      });
      if (existed) {
        await gh(`/git/refs/heads/${encodeURIComponent(cleanBranch)}`, {
          method: "PATCH", body: { sha: commit.sha, force: false }
        });
      } else {
        await gh("/git/refs", {
          method: "POST", body: { ref: `refs/heads/${cleanBranch}`, sha: commit.sha }
        });
      }
      return {
        ok: true, repo: repo(), branch: cleanBranch, base: baseBranch,
        commit: commit.sha, files: cleanFiles.map((f) => f.path), url: commit.html_url || ""
      };
    },

    /** Open a pull request from a Marcus branch (never main/master as head). */
    async createPr({ confirm, approval = true, branch, title, body = "", base = "" }) {
      if (confirm !== GITHUB_PUSH_CONFIRMATION || approval !== true) {
        throw githubProblem("APPROVAL_REQUIRED", "Explicit phone Allow is required before opening a PR.");
      }
      const head = validateBranch(branch, env);
      const target = base || await this.defaultBranch();
      if (head === target) throw githubProblem("INVALID_PR_HEAD", "PR head must differ from base branch.");
      const pr = await gh("/pulls", {
        method: "POST",
        body: {
          title: String(title || "Marcus voice feature").trim().slice(0, 140),
          head, base: target,
          body: String(body || "Built via voice command on Saif's phone (Marcus). CI + review required.").slice(0, 4000)
        }
      });
      return {
        ok: true, repo: repo(), number: pr.number, branch: head, base: target,
        url: pr.html_url || "", state: pr.state || "open"
      };
    },

    async pullRequest(number) {
      const n = Number(number);
      if (!Number.isInteger(n) || n <= 0) throw githubProblem("INVALID_PR_NUMBER", "Provide a positive PR number.");
      return gh(`/pulls/${n}`);
    },

    async checkRuns(sha) {
      if (!sha || !/^[a-f0-9]{7,40}$/i.test(String(sha))) {
        throw githubProblem("INVALID_SHA", "Provide a valid commit SHA.");
      }
      return gh(`/commits/${encodeURIComponent(sha)}/check-runs?per_page=100`);
    },

    async listPullRequests({ state = "open", limit = 8 } = {}) {
      const rows = await gh(`/pulls?state=${state === "all" ? "all" : "open"}&per_page=${Math.min(20, Math.max(1, Number(limit) || 8))}`);
      return {
        ok: true, repo: repo(),
        pulls: (Array.isArray(rows) ? rows : []).map((p) => ({
          number: p.number, title: String(p.title || "").slice(0, 140),
          state: p.state, url: p.html_url || "", head: p.head?.ref || "", base: p.base?.ref || "",
          mergeable: p.mergeable === true
        }))
      };
    },

    /** Merge only after explicit approval AND green CI checks. */
    async merge({ confirm, approval, number, sha = "" }) {
      const n = Number(number);
      if (confirm !== GITHUB_MERGE_CONFIRMATION || approval !== true) {
        throw githubProblem("APPROVAL_REQUIRED", "Explicit phone Allow (GITHUB_MERGE) is required before merging.");
      }
      if (!Number.isInteger(n) || n <= 0) throw githubProblem("INVALID_PR_NUMBER", "Provide a positive PR number.");
      const pr = await this.pullRequest(n);
      const headSha = String(sha || pr.head?.sha || "");
      const checks = await this.checkRuns(headSha);
      validateMergeGuard({ confirm, approval, pr, checks });
      const result = await gh(`/pulls/${n}/merge`, {
        method: "PUT",
        body: { sha: headSha, merge_method: "merge" }
      });
      return {
        ok: true, repo: repo(), number: n, merged: result.merged === true,
        sha: result.sha || headSha, message: result.message || ""
      };
    }
  };
}
