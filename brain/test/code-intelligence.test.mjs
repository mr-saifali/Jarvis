import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, mkdirSync, writeFileSync, symlinkSync, rmSync, chmodSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { spawnSync } from "node:child_process";
import { createApiHandler } from "../api/index.mjs";
import {
  CODE_READ_CONFIRMATION,
  CODE_INTELLIGENCE_LIMITS,
  CodeIntelligence,
  heuristicDependencies,
  heuristicOutline,
  redactCodeText
} from "../src/code-intelligence.mjs";

const OWNER = "device:code-test";
const rgAvailable = spawnSync("rg", ["--version"], { encoding: "utf8" }).status === 0;

function fixture(t) {
  const root = mkdtempSync(path.join(tmpdir(), "jarvis-code-intelligence-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  mkdirSync(path.join(root, "src", "nested"), { recursive: true });
  mkdirSync(path.join(root, "node_modules", "private"), { recursive: true });
  writeFileSync(path.join(root, "src", "app.mjs"), [
    'import { helper } from "./nested/helper.mjs";',
    'const password = "fixture-secret-value";',
    "export function runTask() {",
    '  return helper("literal-needle");',
    "}",
    "class TaskRunner {}",
    ""
  ].join("\n"));
  writeFileSync(path.join(root, "src", "nested", "helper.mjs"), 'export const helper = (value) => value; // literal-needle\n');
  writeFileSync(path.join(root, "src", "sample.py"), 'from pkg import thing\nimport os\n\ndef python_task():\n    return "literal-needle"\n');
  writeFileSync(path.join(root, ".env"), "literal-needle=do-not-read\n");
  writeFileSync(path.join(root, "node_modules", "private", "hidden.mjs"), "literal-needle\n");
  writeFileSync(path.join(root, "src", "large.mjs"), "x".repeat(CODE_INTELLIGENCE_LIMITS.maxFileBytes + 1));
  return root;
}

function client(root, extraEnv = {}) {
  return new CodeIntelligence({
    env: {
      JARVIS_CODE_INTELLIGENCE: "true",
      JARVIS_CODE_ROOT: root,
      JARVIS_CODE_OWNERS: JSON.stringify([OWNER]),
      ...extraEnv
    }
  });
}

const read = (owner = OWNER, confirmation = CODE_READ_CONFIRMATION) => ({ owner, confirmation });

test("code intelligence is default-deny and reports only implemented heuristic capabilities", async (t) => {
  const root = fixture(t);
  const disabled = new CodeIntelligence({ env: { JARVIS_CODE_ROOT: root, JARVIS_CODE_OWNERS: OWNER } });
  assert.equal((await disabled.status()).configured, false);
  await assert.rejects(disabled.search({ ...read(), query: "literal-needle" }), (error) => error.code === "CODE_INTELLIGENCE_SETUP_REQUIRED");

  const noOwners = new CodeIntelligence({ env: { JARVIS_CODE_INTELLIGENCE: "true", JARVIS_CODE_ROOT: root } });
  await assert.rejects(noOwners.search({ ...read(), query: "literal-needle" }), (error) => error.code === "CODE_INTELLIGENCE_SETUP_REQUIRED");

  const status = await client(root).status();
  assert.equal(status.configured, true);
  assert.equal(status.status, "configured_unverified");
  assert.equal(status.liveVerified, false);
  assert.equal(status.semanticAnalysis, false);
  assert.equal(status.capabilities.treeSitter, false);
  assert.equal(status.capabilities.lsp, false);
  assert.equal(status.capabilities.semgrep, false);
});

test("literal rg search is bounded, scoped, redacted, and excludes denied files", { skip: !rgAvailable && "ripgrep is not installed" }, async (t) => {
  const root = fixture(t);
  const code = client(root);
  const result = await code.search({ ...read(), query: "literal-needle", limit: 1 });
  assert.equal(result.queryType, "literal");
  assert.equal(result.semantic, false);
  assert.equal(result.matches.length, 1);
  assert.equal(result.truncated, true);
  assert.equal(JSON.stringify(result).includes("fixture-secret-value"), false);
  assert.equal(JSON.stringify(result).includes("do-not-read"), false);
  assert.equal(result.matches.some((match) => match.path.includes("node_modules")), false);

  const scoped = await code.search({ ...read(), query: "literal-needle", path: "src/nested" });
  assert.deepEqual(scoped.matches.map((match) => match.path), ["src/nested/helper.mjs"]);
  assert.equal(scoped.matches[0].line, 1);

  const literal = await code.search({ ...read(), query: "helper(", path: "src" });
  assert.equal(literal.matches.length, 1, "regex metacharacters must be treated literally");
  const absent = await code.search({ ...read(), query: "not-present-anywhere" });
  assert.deepEqual(absent.matches, []);
});

test("owner, confirmation, query, result, and path boundaries fail closed", { skip: !rgAvailable && "ripgrep is not installed" }, async (t) => {
  const root = fixture(t);
  const code = client(root);
  await assert.rejects(code.search({ ...read("device:other"), query: "literal-needle" }), (error) => error.status === 403 && error.code === "CODE_OWNER_DENIED");
  await assert.rejects(code.search({ owner: OWNER, query: "literal-needle" }), (error) => error.code === "CONFIRMATION_REQUIRED");
  await assert.rejects(code.search({ ...read(), query: "" }), (error) => error.code === "INVALID_CODE_QUERY");
  await assert.rejects(code.search({ ...read(), query: "x".repeat(201) }), (error) => error.code === "INVALID_CODE_QUERY");
  await assert.rejects(code.search({ ...read(), query: "x", limit: 101 }), (error) => error.code === "INVALID_CODE_LIMIT");
  await assert.rejects(code.search({ ...read(), query: { text: "literal-needle" } }), (error) => error.code === "INVALID_CODE_QUERY");
  await assert.rejects(code.search({ ...read(), query: "x", path: 0 }), (error) => error.code === "INVALID_CODE_PATH");
  for (const candidate of ["../outside.mjs", "/etc/passwd", "src/../../outside.mjs", "src\\app.mjs", ".env", "node_modules/private/hidden.mjs"]) {
    await assert.rejects(code.outline({ ...read(), path: candidate }), (error) => ["INVALID_CODE_PATH", "CODE_PATH_DENIED"].includes(error.code), candidate);
  }
  await assert.rejects(code.outline({ ...read(), path: "src/large.mjs" }), (error) => error.code === "CODE_FILE_TOO_LARGE");
});

test("symlinks are not followed for direct reads or search scopes", { skip: !rgAvailable && "ripgrep is not installed" }, async (t) => {
  const root = fixture(t);
  const outside = mkdtempSync(path.join(tmpdir(), "jarvis-code-outside-"));
  t.after(() => rmSync(outside, { recursive: true, force: true }));
  writeFileSync(path.join(outside, "outside.mjs"), "export function outside() { return 'literal-needle'; }\n");
  symlinkSync(outside, path.join(root, "src", "linked"), "dir");
  symlinkSync(path.join(outside, "outside.mjs"), path.join(root, "src", "linked.mjs"), "file");
  const code = client(root);
  await assert.rejects(code.outline({ ...read(), path: "src/linked.mjs" }), (error) => error.code === "CODE_SYMLINK_DENIED");
  await assert.rejects(code.search({ ...read(), query: "literal-needle", path: "src/linked" }), (error) => error.code === "CODE_SYMLINK_DENIED");
  const result = await code.search({ ...read(), query: "outside" });
  assert.equal(result.matches.some((match) => match.path.includes("linked")), false);
});

test("outline and dependencies are explicitly heuristic static extraction", async (t) => {
  const root = fixture(t);
  const code = client(root);
  const outline = await code.outline({ ...read(), path: "src/app.mjs" });
  assert.equal(outline.semantic, false);
  assert.equal(outline.heuristic, true);
  assert.deepEqual(outline.symbols.map((symbol) => symbol.name), ["runTask", "TaskRunner"]);
  const dependencies = await code.dependencies({ ...read(), path: "src/app.mjs" });
  assert.deepEqual(dependencies.dependencies.map((dependency) => dependency.specifier), ["./nested/helper.mjs"]);
  const python = await code.dependencies({ ...read(), path: "src/sample.py" });
  assert.deepEqual(python.dependencies.map((dependency) => dependency.specifier), ["pkg", "os"]);

  const dynamic = heuristicDependencies("dynamic.mjs", 'const x = import("./dynamic.mjs");\nexport { x } from "./static.mjs";');
  assert.deepEqual(dynamic.dependencies.map((dependency) => dependency.specifier), ["./static.mjs"]);
  const commented = heuristicOutline("comment.mjs", '// function notReal() {}\nfunction real() {}');
  assert.equal(commented.semantic, false);
  assert.equal(commented.symbols.some((symbol) => symbol.name === "notReal"), true, "known heuristic false positive is documented");
});

test("redaction covers common assignment and authorization forms without returning raw secrets", () => {
  const redacted = redactCodeText('password="hello world" token=abc-def-1234567890 Authorization: Bearer abcdefghijklmnop "apiKey": "json secret"');
  assert.equal(redacted.includes("hello world"), false);
  assert.equal(redacted.includes("json secret"), false);
  assert.equal(redacted.includes("abc-def-1234567890"), false);
  assert.equal(redacted.includes("abcdefghijklmnop"), false);
  assert.equal(redacted.length <= CODE_INTELLIGENCE_LIMITS.maxResultChars, true);
  const large = redactCodeText(`${"x".repeat(2_000_000)} password="late-secret"`);
  assert.equal(large.length <= CODE_INTELLIGENCE_LIMITS.maxResultChars, true);
  assert.equal(large.includes("late-secret"), false);
  assert.equal(redactCodeText("abcdef", 3).length <= 3, true);
});

async function invokeApi(handler, { method = "POST", url, token = null, body = {} }) {
  return new Promise((resolve, reject) => {
    const req = {
      method,
      url,
      headers: { "content-type": "application/json", ...(token ? { "x-jarvis-token": token } : {}) },
      body
    };
    const res = {
      statusCode: 200,
      setHeader() {},
      end(chunk) {
        try { resolve({ status: this.statusCode, data: JSON.parse(chunk || "{}") }); } catch (error) { reject(error); }
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });
}

test("authenticated API derives owner, requires confirmation, and rejects caller scope escalation", { skip: !rgAvailable && "ripgrep is not installed" }, async (t) => {
  const root = fixture(t);
  const token = "ab".repeat(32);
  const otherToken = "cd".repeat(32);
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ "code-phone": token, "other-phone": otherToken });
  t.after(() => {
    if (previous === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
    else process.env.JARVIS_DEVICE_TOKENS = previous;
  });
  const handler = createApiHandler(() => ({ mode: "test" }), {
    codeEnv: {
      JARVIS_CODE_INTELLIGENCE: "true",
      JARVIS_CODE_ROOT: root,
      JARVIS_CODE_OWNERS: JSON.stringify(["device:code-phone"])
    }
  });
  const request = { query: "literal-needle", confirm: CODE_READ_CONFIRMATION };

  const anonymous = await invokeApi(handler, { url: "/api/code/search", body: request });
  assert.equal(anonymous.status, 401);
  const unconfirmed = await invokeApi(handler, { url: "/api/code/search", token, body: { query: "literal-needle" } });
  assert.equal(unconfirmed.status, 400);
  assert.equal(unconfirmed.data.code, "CONFIRMATION_REQUIRED");
  const escalation = await invokeApi(handler, {
    url: "/api/code/search", token, body: { ...request, owner: "device:other-phone", root: "/" }
  });
  assert.equal(escalation.status, 400);
  assert.equal(escalation.data.code, "SERVER_CONTROLLED_CODE_SCOPE");
  const wrongOwner = await invokeApi(handler, { url: "/api/code/search", token: otherToken, body: request });
  assert.equal(wrongOwner.status, 403);
  assert.equal(wrongOwner.data.code, "CODE_OWNER_DENIED");
  const success = await invokeApi(handler, { url: "/api/code/search", token, body: request });
  assert.equal(success.status, 200, JSON.stringify(success.data));
  assert.equal(success.data.ok, true);
  assert.equal(success.data.matches.length > 0, true);
  const outline = await invokeApi(handler, {
    url: "/api/code/outline", token, body: { path: "src/app.mjs", confirm: CODE_READ_CONFIRMATION }
  });
  assert.equal(outline.status, 200);
  assert.equal(outline.data.semantic, false);
  const status = await invokeApi(handler, { method: "GET", url: "/api/code/status", token });
  assert.equal(status.status, 200);
  assert.equal(status.data.liveVerified, false);
});

test("rg execution failures, timeouts, and output floods are sanitized and bounded", async (t) => {
  const root = fixture(t);
  const missing = new CodeIntelligence({
    env: { JARVIS_CODE_INTELLIGENCE: "true", JARVIS_CODE_ROOT: root, JARVIS_CODE_OWNERS: OWNER },
    rgPath: path.join(root, "missing-rg")
  });
  await assert.rejects(missing.search({ ...read(), query: "literal-needle" }), (error) => error.code === "CODE_SEARCH_UNAVAILABLE" && !error.message.includes(root));

  const failingRg = path.join(root, "failing-rg");
  writeFileSync(failingRg, "#!/bin/sh\nexit 2\n");
  chmodSync(failingRg, 0o755);
  const failing = new CodeIntelligence({
    env: { JARVIS_CODE_INTELLIGENCE: "true", JARVIS_CODE_ROOT: root, JARVIS_CODE_OWNERS: OWNER },
    rgPath: failingRg
  });
  await assert.rejects(failing.search({ ...read(), query: "literal-needle" }), (error) => error.code === "CODE_SEARCH_FAILED");

  const slowRg = path.join(root, "slow-rg");
  writeFileSync(slowRg, "#!/bin/sh\nexec sleep 10\n");
  chmodSync(slowRg, 0o755);
  const slow = new CodeIntelligence({
    env: { JARVIS_CODE_INTELLIGENCE: "true", JARVIS_CODE_ROOT: root, JARVIS_CODE_OWNERS: OWNER },
    rgPath: slowRg,
    processLimits: { timeoutMs: 100, maxOutputBytes: 999_999_999 }
  });
  await assert.rejects(slow.search({ ...read(), query: "literal-needle" }), (error) => error.code === "CODE_SEARCH_TIMEOUT");
  assert.equal((await slow.status()).limits.timeoutMs, 100, "test injection may lower but not raise the hard timeout");

  const floodRg = path.join(root, "flood-rg");
  writeFileSync(floodRg, "#!/bin/sh\nprintf '%4096s' x\n");
  chmodSync(floodRg, 0o755);
  const flood = new CodeIntelligence({
    env: { JARVIS_CODE_INTELLIGENCE: "true", JARVIS_CODE_ROOT: root, JARVIS_CODE_OWNERS: OWNER },
    rgPath: floodRg,
    processLimits: { maxOutputBytes: 1_024 }
  });
  await assert.rejects(flood.search({ ...read(), query: "literal-needle" }), (error) => error.code === "CODE_SEARCH_TOO_LARGE");
});
