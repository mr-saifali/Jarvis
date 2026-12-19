import { spawn } from "node:child_process";
import { constants as fsConstants } from "node:fs";
import fs from "node:fs/promises";
import path from "node:path";
import { normalizeOwner } from "./terminal/contracts.mjs";

export const CODE_READ_CONFIRMATION = "READ_CODE";
export const CODE_INTELLIGENCE_LIMITS = Object.freeze({
  maxQueryChars: 200,
  maxResults: 100,
  maxResultChars: 500,
  maxFileBytes: 512 * 1_024,
  maxSymbols: 100,
  maxDependencies: 100,
  maxOutputBytes: 2 * 1_024 * 1_024,
  timeoutMs: 5_000
});

// Search is deliberately limited to text source/document types. This keeps
// credentials, binary artifacts, and unrelated host files out of rg's input.
const SOURCE_EXTENSIONS = new Set([
  ".js", ".mjs", ".cjs", ".ts", ".mts", ".cts", ".jsx", ".tsx",
  ".kt", ".kts", ".py", ".java", ".go", ".rs", ".c", ".h", ".cc", ".cpp",
  ".cs", ".php", ".rb", ".sh", ".sql", ".json", ".md", ".txt", ".yaml", ".yml", ".toml"
]);
const DENIED_SEGMENTS = new Set([
  ".git", "node_modules", ".venv", "venv", "__pycache__", ".idea", ".gradle",
  "build", "dist", "coverage", ".next", ".cache", "vendor"
]);
const DENIED_FILES = new Set([
  ".env", ".npmrc", ".netrc", "id_rsa", "id_ed25519", "credentials",
  "credentials.json", "service-account.json", "secrets.json", "secret.json"
]);
const SECRET_FILE_PATTERN = /(?:^|\.)(?:env|pem|key|p12|pfx|jks|keystore)(?:\.|$)/i;

export class CodeIntelligenceError extends Error {
  constructor(code, message, status = 400) {
    super(message);
    this.name = "CodeIntelligenceError";
    this.code = code;
    this.status = status;
  }
}

function problem(code, message, status = 400) {
  throw new CodeIntelligenceError(code, message, status);
}

function cleanRelative(value, { allowEmpty = false } = {}) {
  if (value !== undefined && value !== null && typeof value !== "string") {
    problem("INVALID_CODE_PATH", "Repository paths must be strings.");
  }
  const text = String(value ?? "").trim();
  if (!text && allowEmpty) return "";
  if (!text || text.length > 500 || text.includes("\u0000") || text.includes("\\") || path.isAbsolute(text)) {
    problem("INVALID_CODE_PATH", "Use a relative repository path.");
  }
  const normalized = path.posix.normalize(text);
  if (normalized === ".." || normalized.startsWith("../") || normalized.split("/").some((part) => !part || part === "." || part === "..")) {
    problem("INVALID_CODE_PATH", "Repository path escapes the configured root.");
  }
  const segments = normalized.split("/");
  if (segments.some((part) => {
    const lower = part.toLowerCase();
    return DENIED_SEGMENTS.has(lower) || DENIED_FILES.has(lower) || lower.startsWith(".env") || SECRET_FILE_PATTERN.test(part);
  })) {
    problem("CODE_PATH_DENIED", "This repository path is excluded from code intelligence.");
  }
  return normalized;
}

function insideRoot(root, candidate) {
  const relative = path.relative(root, candidate);
  return relative === "" || (!relative.startsWith(".." + path.sep) && relative !== ".." && !path.isAbsolute(relative));
}

async function assertNoSymlink(root, relative) {
  let current = root;
  for (const segment of relative.split("/").filter(Boolean)) {
    current = path.join(current, segment);
    let stat;
    try {
      stat = await fs.lstat(current);
    } catch {
      problem("CODE_PATH_NOT_FOUND", "The requested repository path was not found.", 404);
    }
    if (stat.isSymbolicLink()) problem("CODE_SYMLINK_DENIED", "Symbolic links are not followed by code intelligence.");
  }
}

async function resolveExisting(root, relative, { directory = false } = {}) {
  const clean = cleanRelative(relative, { allowEmpty: directory });
  const candidate = path.resolve(root, clean);
  if (!insideRoot(root, candidate)) problem("INVALID_CODE_PATH", "Repository path escapes the configured root.");
  if (clean) await assertNoSymlink(root, clean);
  let stat;
  try {
    stat = await fs.stat(candidate);
  } catch {
    problem("CODE_PATH_NOT_FOUND", "The requested repository path was not found.", 404);
  }
  if (directory ? !stat.isDirectory() : !stat.isFile()) {
    problem("INVALID_CODE_PATH", directory ? "A repository directory is required." : "A regular repository file is required.");
  }
  return { clean, absolute: candidate, stat };
}

async function readSource(root, relative) {
  const resolved = await resolveExisting(root, relative);
  if (!SOURCE_EXTENSIONS.has(path.extname(resolved.clean).toLowerCase())) {
    problem("CODE_FILE_TYPE_DENIED", "Only supported source/document file types can be inspected.");
  }
  if (resolved.stat.size > CODE_INTELLIGENCE_LIMITS.maxFileBytes) {
    problem("CODE_FILE_TOO_LARGE", "The requested source file exceeds the inspection limit.", 413);
  }
  let handle;
  try {
    // O_NOFOLLOW protects the final component; every parent was checked above.
    handle = await fs.open(resolved.absolute, fsConstants.O_RDONLY | (fsConstants.O_NOFOLLOW || 0));
    const stat = await handle.stat();
    if (!stat.isFile()) problem("INVALID_CODE_PATH", "A regular repository file is required.");
    // Read at most limit+1 bytes rather than trusting a stat that can change.
    const buffer = Buffer.alloc(CODE_INTELLIGENCE_LIMITS.maxFileBytes + 1);
    let offset = 0;
    while (offset < buffer.length) {
      const { bytesRead } = await handle.read(buffer, offset, buffer.length - offset, offset);
      if (!bytesRead) break;
      offset += bytesRead;
    }
    if (offset > CODE_INTELLIGENCE_LIMITS.maxFileBytes) {
      problem("CODE_FILE_TOO_LARGE", "The requested source file exceeds the inspection limit.", 413);
    }
    return { ...resolved, text: buffer.subarray(0, offset).toString("utf8") };
  } catch (error) {
    if (error instanceof CodeIntelligenceError) throw error;
    problem("CODE_READ_FAILED", "The source file could not be read safely.", 422);
  } finally {
    await handle?.close().catch(() => {});
  }
}

/** Best-effort snippet redaction; denied files are excluded before rg runs. */
export function redactCodeText(value, maxChars = CODE_INTELLIGENCE_LIMITS.maxResultChars) {
  const limit = Number.isSafeInteger(maxChars) && maxChars >= 0
    ? Math.min(maxChars, CODE_INTELLIGENCE_LIMITS.maxResultChars)
    : CODE_INTELLIGENCE_LIMITS.maxResultChars;
  const raw = String(value ?? "");
  // Redaction runs before the final snippet clip, so bound its input too.
  // Otherwise one multi-megabyte rg line could make regex work unbounded.
  const inputLimit = Math.max(4_096, limit * 4);
  const wasTruncated = raw.length > inputLimit;
  const clip = (text) => {
    if (!wasTruncated && text.length <= limit) return text;
    const marker = "…[truncated]";
    if (limit <= marker.length) return marker.slice(0, limit);
    return text.slice(0, limit - marker.length) + marker;
  };
  let text = raw.slice(0, inputLimit).replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/g, " ");
  text = text.replace(/-----BEGIN [^-\n]*PRIVATE KEY-----[\s\S]*?-----END [^-\n]*PRIVATE KEY-----/g, "[REDACTED PRIVATE KEY]");
  text = text.replace(/\b(?:Bearer|Basic)\s+[A-Za-z0-9._~+/=-]{8,}/gi, "[REDACTED AUTHORIZATION]");
  const secretKey = String.raw`(?:api[_-]?key|access[_-]?token|auth[_-]?token|refresh[_-]?token|id[_-]?token|token|secret|password|passwd|client[_-]?secret|private[_-]?key)`;
  // Handle quoted values (including spaces/escaped quotes) before unquoted
  // assignments. JSON keys may themselves be quoted.
  text = text.replace(new RegExp(String.raw`(["']?${secretKey}["']?\s*[:=]\s*)("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*')`, "gi"), (_match, prefix, quoted) => `${prefix}${quoted[0]}[REDACTED]${quoted[0]}`);
  text = text.replace(new RegExp(String.raw`(["']?${secretKey}["']?\s*[:=]\s*)([^\s,"'}{]+)`, "gi"), "$1[REDACTED]");
  text = text.replace(/\b[A-Za-z0-9_\-]{32,}\b/g, (match) => /^(?:[a-f0-9]{32,}|[A-Za-z0-9_-]{40,})$/i.test(match) ? "[REDACTED]" : match);
  if (/-----BEGIN [^-\n]*PRIVATE KEY-----/.test(text)) return clip("[REDACTED SENSITIVE LINE]");
  return clip(text);
}

function runProcess(command, args, { cwd, timeoutMs, maxOutputBytes }) {
  return new Promise((resolve, reject) => {
    let child;
    try {
      child = spawn(command, args, {
        cwd,
        shell: false,
        stdio: ["ignore", "pipe", "pipe"],
        // Do not inherit RIPGREP_CONFIG_PATH or other caller-controlled rg
        // options; in particular rg --pre must never come from the environment.
        env: { PATH: process.env.PATH || "/usr/bin:/bin", LANG: "C", LC_ALL: "C" }
      });
    } catch {
      reject(new CodeIntelligenceError("CODE_SEARCH_UNAVAILABLE", "ripgrep is unavailable.", 503));
      return;
    }
    let stdout = Buffer.alloc(0);
    let stderr = Buffer.alloc(0);
    let settled = false;
    const finish = (callback, value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      callback(value);
    };
    const timer = setTimeout(() => {
      child.kill("SIGKILL");
      finish(reject, new CodeIntelligenceError("CODE_SEARCH_TIMEOUT", "Code search timed out.", 504));
    }, timeoutMs);
    child.on("error", () => finish(reject, new CodeIntelligenceError("CODE_SEARCH_UNAVAILABLE", "ripgrep is unavailable.", 503)));
    const onStreamError = () => {
      child.kill("SIGKILL");
      finish(reject, new CodeIntelligenceError("CODE_SEARCH_FAILED", "ripgrep output could not be read safely.", 422));
    };
    child.stdout.on("error", onStreamError);
    child.stderr.on("error", onStreamError);
    child.stdout.on("data", (chunk) => {
      if (settled) return;
      const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
      if (stdout.length + buffer.length > maxOutputBytes) {
        child.kill("SIGKILL");
        finish(reject, new CodeIntelligenceError("CODE_SEARCH_TOO_LARGE", "Code search exceeded its output bound.", 413));
        return;
      }
      stdout = Buffer.concat([stdout, buffer]);
    });
    child.stderr.on("data", (chunk) => {
      if (settled) return;
      const buffer = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk);
      stderr = Buffer.concat([stderr, buffer.subarray(0, Math.max(0, 16_000 - stderr.length))]);
    });
    child.on("close", (code, signal) => finish(resolve, { code, signal, stdout, stderr }));
  });
}

function parseRgMatches(stdout, root, limit) {
  const matches = [];
  let truncated = false;
  for (const line of stdout.toString("utf8").split("\n")) {
    if (!line.trim()) continue;
    let event;
    try { event = JSON.parse(line); } catch { continue; }
    if (event.type !== "match") continue;
    const data = event.data || {};
    const rawPath = data.path?.text;
    if (typeof rawPath !== "string") continue;
    const absolute = path.resolve(root, rawPath);
    if (!insideRoot(root, absolute)) continue;
    const relative = path.relative(root, absolute).split(path.sep).join("/");
    try {
      cleanRelative(relative);
      if (!SOURCE_EXTENSIONS.has(path.extname(relative).toLowerCase())) continue;
    } catch { continue; }
    const submatch = data.submatches?.[0];
    matches.push({
      path: relative,
      line: Number.isInteger(data.line_number) ? data.line_number : null,
      column: submatch && Number.isInteger(submatch.start) ? submatch.start + 1 : null,
      text: redactCodeText(data.lines?.text || "")
    });
    if (matches.length >= limit) {
      truncated = true;
      break;
    }
  }
  return { matches, truncated };
}

function lineNumberAt(text, index) {
  return text.slice(0, index).split("\n").length;
}

function uniquePush(list, seen, value, max) {
  const key = JSON.stringify(value);
  if (seen.has(key) || list.length >= max) return false;
  seen.add(key);
  list.push(value);
  return true;
}

/** Deliberately heuristic outline; this is not an AST or LSP symbol graph. */
export function heuristicOutline(relative, text) {
  const extension = path.extname(relative).toLowerCase();
  const symbols = [];
  const seen = new Set();
  let limitReached = false;
  const patterns = extension === ".py"
    ? [[/^\s*(?:async\s+)?def\s+([A-Za-z_]\w*)/gm, "function"], [/^\s*class\s+([A-Za-z_]\w*)/gm, "class"]]
    : [".kt", ".kts"].includes(extension)
      ? [[/\bfun\s+(?:<[^>]+>\s*)?([A-Za-z_]\w*)/g, "function"], [/\b(?:class|interface|object)\s+([A-Za-z_]\w*)/g, "type"]]
      : [[/\b(?:async\s+)?function\s+([A-Za-z_$][\w$]*)/g, "function"], [/\bclass\s+([A-Za-z_$][\w$]*)/g, "class"], [/\binterface\s+([A-Za-z_$][\w$]*)/g, "interface"], [/\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?\(/g, "function"]];
  for (const [pattern, kind] of patterns) {
    for (const match of text.matchAll(pattern)) {
      const value = { name: match[1], kind, line: lineNumberAt(text, match.index || 0) };
      const key = JSON.stringify(value);
      if (seen.has(key)) continue;
      if (!uniquePush(symbols, seen, value, CODE_INTELLIGENCE_LIMITS.maxSymbols)) {
        limitReached = true;
        break;
      }
    }
    if (limitReached) break;
  }
  symbols.sort((a, b) => a.line - b.line || a.name.localeCompare(b.name));
  return {
    path: relative,
    symbols,
    truncated: limitReached,
    heuristic: true,
    semantic: false,
    note: "Regex-based outline only; comments/strings can cause false positives; not Tree-sitter, AST-grep, or LSP."
  };
}

/** Static import specifiers only; no package execution or arbitrary resolution. */
export function heuristicDependencies(relative, text) {
  const extension = path.extname(relative).toLowerCase();
  const dependencies = [];
  const seen = new Set();
  let limitReached = false;
  const add = (specifier, kind, index) => {
    if (limitReached || typeof specifier !== "string" || !specifier || specifier.length > 500) return;
    const key = `${kind}:${specifier}`;
    if (seen.has(key)) return;
    if (dependencies.length >= CODE_INTELLIGENCE_LIMITS.maxDependencies) {
      limitReached = true;
      return;
    }
    seen.add(key);
    dependencies.push({ specifier, kind, line: lineNumberAt(text, index || 0), local: specifier.startsWith(".") });
  };
  if (extension === ".py") {
    for (const match of text.matchAll(/^\s*from\s+([A-Za-z0-9_.]+)\s+import\s+/gm)) add(match[1], "from-import", match.index);
    for (const match of text.matchAll(/^\s*import\s+([A-Za-z0-9_.]+)/gm)) add(match[1], "import", match.index);
  } else if ([".kt", ".kts", ".java", ".go"].includes(extension)) {
    for (const match of text.matchAll(/^\s*import\s+(?:\(\s*)?["']?([A-Za-z0-9_.\-/]+)/gm)) add(match[1], "import", match.index);
  } else {
    // Bounded to a single statement; dynamic import() is intentionally excluded.
    for (const match of text.matchAll(/\b(?:import|export)\s+([^;\n]*?\s+from\s+)?["']([^"'\n]+)["']/g)) add(match[2], "module", match.index);
    for (const match of text.matchAll(/\brequire\s*\(\s*["']([^"'\n]+)["']\s*\)/g)) add(match[1], "require", match.index);
  }
  return {
    path: relative,
    dependencies,
    truncated: limitReached,
    heuristic: true,
    semantic: false,
    note: "Static specifier extraction only; aliases, dynamic imports, and build resolution are not analyzed."
  };
}

function configuredOwners(env) {
  const raw = String(env.JARVIS_CODE_OWNERS || "").trim();
  if (!raw) return new Set();
  let values;
  try {
    const parsed = JSON.parse(raw);
    values = Array.isArray(parsed) ? parsed : raw.split(",");
  } catch {
    values = raw.split(",");
  }
  const owners = new Set();
  for (const value of values) {
    try { owners.add(normalizeOwner(value)); } catch { /* invalid entries never grant access */ }
  }
  return owners;
}

function searchGlobs() {
  const args = [];
  for (const segment of DENIED_SEGMENTS) args.push("--glob", `!**/${segment}/**`);
  for (const file of DENIED_FILES) args.push("--glob", `!**/${file}`);
  args.push("--glob", "!**/.env*", "--glob", "!**/*.{pem,key,p12,pfx,jks,keystore}");
  for (const extension of SOURCE_EXTENSIONS) args.push("--glob", `**/*${extension}`);
  return args;
}

export class CodeIntelligence {
  constructor({ env = process.env, rgPath = null, processLimits = {} } = {}) {
    this.env = env;
    this.rgPath = rgPath || env.JARVIS_RG_PATH || "rg";
    // Injectability is for isolated tests/workers and may only lower the
    // hard maxima; request JSON cannot reach these constructor options.
    const lowerBound = (value, maximum) => Number.isSafeInteger(value) && value > 0 ? Math.min(value, maximum) : maximum;
    this.timeoutMs = lowerBound(processLimits.timeoutMs, CODE_INTELLIGENCE_LIMITS.timeoutMs);
    this.maxOutputBytes = lowerBound(processLimits.maxOutputBytes, CODE_INTELLIGENCE_LIMITS.maxOutputBytes);
    this.root = null;
    this.configurationError = null;
    const enabled = env.JARVIS_CODE_INTELLIGENCE === "true";
    const configuredRoot = String(env.JARVIS_CODE_ROOT || "").trim();
    if (!enabled || !configuredRoot || !path.isAbsolute(configuredRoot) || configuredRoot.includes("\u0000")) {
      this.configurationError = new CodeIntelligenceError("CODE_INTELLIGENCE_SETUP_REQUIRED", "Code intelligence requires explicit JARVIS_CODE_INTELLIGENCE=true and an absolute JARVIS_CODE_ROOT.", 503);
    }
    this.owners = configuredOwners(env);
    if (enabled && configuredRoot && this.owners.size === 0) {
      this.configurationError = new CodeIntelligenceError("CODE_INTELLIGENCE_SETUP_REQUIRED", "Code intelligence requires an explicit JARVIS_CODE_OWNERS allowlist.", 503);
    }
    this.configuredRoot = configuredRoot;
  }

  async init() {
    if (this.root || this.configurationError) return;
    try {
      const real = await fs.realpath(this.configuredRoot);
      const stat = await fs.stat(real);
      if (!stat.isDirectory()) throw new Error("not a directory");
      this.root = real;
    } catch {
      this.configurationError = new CodeIntelligenceError("CODE_INTELLIGENCE_SETUP_REQUIRED", "The configured code repository root is unavailable.", 503);
    }
  }

  async status() {
    await this.init();
    const configured = !this.configurationError && Boolean(this.root);
    return {
      ok: true,
      configured,
      status: configured ? "configured_unverified" : "setup_required",
      implementation: "ripgrep_literal_and_heuristic_static_analysis",
      liveVerified: false,
      semanticAnalysis: false,
      capabilities: {
        literalReferences: configured,
        heuristicOutline: configured,
        staticImportSpecifiers: configured,
        treeSitter: false,
        lsp: false,
        semgrep: false,
        diagnostics: false
      },
      limits: { ...CODE_INTELLIGENCE_LIMITS, timeoutMs: this.timeoutMs, maxOutputBytes: this.maxOutputBytes },
      note: "Configuration and local implementation are not a repository-wide semantic index or live quality benchmark."
    };
  }

  async authorize(owner, confirmation) {
    await this.init();
    if (this.configurationError) throw this.configurationError;
    let scoped;
    try { scoped = normalizeOwner(owner); } catch { problem("UNAUTHORIZED", "A scoped owner is required.", 401); }
    if (!this.owners.has(scoped)) problem("CODE_OWNER_DENIED", "This owner is not allowlisted for repository reading.", 403);
    if (confirmation !== CODE_READ_CONFIRMATION) problem("CONFIRMATION_REQUIRED", "Explicit READ_CODE confirmation is required.", 400);
    return scoped;
  }

  async search({ owner, confirmation, query, path: scope = "", limit = 50 }) {
    await this.authorize(owner, confirmation);
    if (typeof query !== "string") problem("INVALID_CODE_QUERY", "Code query must be a string.");
    const text = query;
    if (!text || text.length > CODE_INTELLIGENCE_LIMITS.maxQueryChars || /[\u0000\r\n]/.test(text)) {
      problem("INVALID_CODE_QUERY", "Use a non-empty single-line literal query within the query limit.");
    }
    if (!["number", "string"].includes(typeof limit)) problem("INVALID_CODE_LIMIT", "Result limit must be numeric.");
    const count = Number(limit);
    if (!Number.isInteger(count) || count < 1 || count > CODE_INTELLIGENCE_LIMITS.maxResults) {
      problem("INVALID_CODE_LIMIT", "Result limit is outside the allowed range.");
    }
    if (typeof scope !== "string") problem("INVALID_CODE_PATH", "Search scope must be a string.");
    const resolvedScope = scope ? await resolveExisting(this.root, scope, { directory: true }) : { clean: "" };
    const args = [
      "--json", "--fixed-strings", "--line-number", "--column", "--no-heading", "--color", "never",
      "--max-count", "20", ...searchGlobs(), "--", text, resolvedScope.clean || "."
    ];
    const result = await runProcess(this.rgPath, args, {
      cwd: this.root,
      timeoutMs: this.timeoutMs,
      maxOutputBytes: this.maxOutputBytes
    });
    if (result.code !== 0 && result.code !== 1) {
      problem("CODE_SEARCH_FAILED", "ripgrep could not complete the bounded search.", 422);
    }
    const parsed = parseRgMatches(result.stdout, this.root, count);
    return {
      ok: true,
      queryType: "literal",
      semantic: false,
      scope: resolvedScope.clean || ".",
      matches: parsed.matches,
      truncated: parsed.truncated,
      note: "Literal textual matches, not semantic definitions or references."
    };
  }

  async outline({ owner, confirmation, path: relative }) {
    await this.authorize(owner, confirmation);
    const source = await readSource(this.root, cleanRelative(relative));
    return { ok: true, ...heuristicOutline(source.clean, source.text) };
  }

  async dependencies({ owner, confirmation, path: relative }) {
    await this.authorize(owner, confirmation);
    const source = await readSource(this.root, cleanRelative(relative));
    return { ok: true, ...heuristicDependencies(source.clean, source.text) };
  }
}

export function createCodeIntelligence(options = {}) {
  return new CodeIntelligence(options);
}
