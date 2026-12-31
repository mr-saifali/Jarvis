import test from "node:test";
import assert from "node:assert/strict";
import {
  createGithubAgent, githubStatus, validateBranch, validateFiles,
  validateMergeGuard, GITHUB_PUSH_CONFIRMATION, GITHUB_MERGE_CONFIRMATION
} from "../src/github/github-agent.mjs";
import { deckCatalog, validateCard, createCloudDeck, DEFAULT_CARDS } from "../src/cloud/deck.mjs";

const env = { JARVIS_GITHUB_TOKEN: "ghp_super_secret_test_value", JARVIS_GITHUB_REPO: "mr-saifali/Jarvis" };

function fakeGithub(overrides = {}) {
  const calls = [];
  const fetchImpl = async (url, opts) => {
    const path = new URL(url).pathname + new URL(url).search;
    const method = opts.method || "GET";
    const body = opts.body ? JSON.parse(opts.body) : null;
    calls.push({ path, method, body });
    if (overrides.handler) return overrides.handler({ path, method, body, calls });
    if (method === "GET" && path === "/repos/mr-saifali/Jarvis") return Response.json({ default_branch: "main" });
    if (method === "GET" && path.includes("/git/ref/heads/main")) return Response.json({ object: { sha: "aaaaaaa1" } });
    if (method === "GET" && path.includes("/git/ref/heads/arena/marcus-feature")) {
      return new Response(JSON.stringify({ message: "Not Found" }), { status: 404 });
    }
    if (method === "POST" && path.endsWith("/git/trees")) return Response.json({ sha: "tree123" });
    if (method === "POST" && path.endsWith("/git/commits")) return Response.json({ sha: "abcdef1234567890", html_url: "https://github.com/abcdef1234567890" });
    if (method === "POST" && path.endsWith("/git/refs")) return Response.json({ ref: "refs/heads/arena/marcus-feature" });
    if (method === "POST" && path.endsWith("/pulls")) return Response.json({ number: 101, state: "open", html_url: "https://github.com/pull/101" });
    if (method === "GET" && path.includes("/commits/abcdef1234567890/check-runs")) return Response.json({ check_runs: [{ name: "build-apk", status: "completed", conclusion: "success" }] });
    if (method === "GET" && path.includes("/pulls/101")) return Response.json({ number: 101, draft: false, mergeable: true, mergeable_state: "clean", head: { sha: "abcdef1234567890" }, base: { ref: "main" } });
    if (method === "PUT" && path.endsWith("/pulls/101/merge")) return Response.json({ merged: true, sha: "abcdef1234567890", message: "Pull Request successfully merged" });
    return new Response(JSON.stringify({ message: "Unexpected request " + method + " " + path }), { status: 404 });
  };
  return { fetchImpl, calls };
}

test("github status never leaks the server token and reports honesty", () => {
  const s = githubStatus(env);
  assert.equal(s.configured, true);
  assert.equal(s.repo, "mr-saifali/Jarvis");
  assert.equal(JSON.stringify(s).includes("ghp_super_secret_test_value"), false);
  assert.equal(githubStatus({}).configured, false);
  assert.match(githubStatus({}).setupHint, /JARVIS_GITHUB_TOKEN/);
});

test("Vercel GITHUB_TOKEN alias works for the Jarvis repo agent", async () => {
  const aliasEnv = { GITHUB_TOKEN: "ghp_vercel_ui_alias_value" };
  const s = githubStatus(aliasEnv);
  assert.equal(s.configured, true);
  assert.equal(s.repo, "mr-saifali/Jarvis");
  assert.equal(JSON.stringify(s).includes("ghp_vercel_ui_alias_value"), false);
  // The alias is accepted; JARVIS_GITHUB_TOKEN takes precedence when both are set.
  const agent = createGithubAgent({ env: aliasEnv, fetchImpl: async (url, opts) => {
    assert.match(opts.headers.Authorization, /Bearer ghp_vercel_ui_alias_value/);
    return Response.json({ default_branch: "main" });
  } });
  assert.equal(agent.status().repo, "mr-saifali/Jarvis");
  assert.equal(await agent.defaultBranch(), "main");
});

test("branch and file validation block main, secrets and binaries", () => {
  assert.equal(validateBranch("arena/marcus-feature", env), "arena/marcus-feature");
  assert.throws(() => validateBranch("main", env), /Unsafe branch/);
  assert.throws(() => validateBranch("feature", env), /arena\/marcus-/);
  assert.throws(() => validateBranch("arena/../main", env), /Unsafe branch/);
  assert.equal(validateFiles([{ path: "brain/src/demo.mjs", content: "export const x = 1;\n" }]).length, 1);
  assert.throws(() => validateFiles([{ path: ".env", content: "TOKEN=1" }]), /excluded/);
  assert.throws(() => validateFiles([{ path: "id_rsa", content: "key" }]), /excluded/);
  assert.throws(() => validateFiles([{ path: "app.apk", content: "bin" }]), /Extension/);
  assert.throws(() => validateFiles([{ path: "src/a.js", content: "-----BEGIN PRIVATE KEY-----\nx" }]), /Private keys/);
});

test("voice-driven push creates prefixed branch, commits and opens PR", async () => {
  const { fetchImpl, calls } = fakeGithub();
  const agent = createGithubAgent({ env, fetchImpl });
  const receipt = await agent.commit({
    confirm: GITHUB_PUSH_CONFIRMATION, approval: true,
    branch: "arena/marcus-feature", message: "Add voice feature",
    files: [{ path: "brain/src/demo.mjs", content: "export const demo = true;\n" }]
  });
  assert.equal(receipt.ok, true);
  assert.equal(receipt.branch, "arena/marcus-feature");
  assert.equal(receipt.commit, "abcdef1234567890");
  assert.ok(calls.some((c) => c.method === "POST" && c.path.endsWith("/git/refs")));
  const pr = await agent.createPr({ confirm: GITHUB_PUSH_CONFIRMATION, approval: true, branch: "arena/marcus-feature", title: "Voice feature" });
  assert.equal(pr.number, 101);
  await assert.rejects(
    () => agent.commit({ confirm: GITHUB_PUSH_CONFIRMATION, approval: false, branch: "arena/marcus-feature", message: "bad", files: [{ path: "a.js", content: "1" }] }),
    /Explicit phone Allow/
  );
});

test("merge refuses without approval, missing CI or failing CI; allows green CI", async () => {
  const { fetchImpl } = fakeGithub();
  const agent = createGithubAgent({ env, fetchImpl });
  await assert.rejects(() => agent.merge({ confirm: GITHUB_MERGE_CONFIRMATION, approval: false, number: 101 }), /Explicit phone Allow/);
  assert.throws(() => validateMergeGuard({
    confirm: GITHUB_MERGE_CONFIRMATION, approval: true,
    pr: { mergeable: true, draft: false }, checks: { check_runs: [] }
  }), /No CI check runs/);
  assert.throws(() => validateMergeGuard({
    confirm: GITHUB_MERGE_CONFIRMATION, approval: true,
    pr: { mergeable: true, draft: false }, checks: { check_runs: [{ name: "test-brain", status: "completed", conclusion: "failure" }] }
  }), /CI check/);
  assert.equal(validateMergeGuard({
    confirm: GITHUB_MERGE_CONFIRMATION, approval: true,
    pr: { mergeable: true, draft: false, mergeable_state: "clean" },
    checks: { check_runs: [{ name: "build-apk", status: "completed", conclusion: "success" }, { name: "release", status: "completed", conclusion: "skipped" }] }
  }), true);
  const merged = await agent.merge({ confirm: GITHUB_MERGE_CONFIRMATION, approval: true, number: 101 });
  assert.equal(merged.merged, true);
});

test("cloud deck validates allow-listed endpoints and returns bounded catalog", () => {
  const catalog = deckCatalog({ ...env, JARVIS_CLOUD_DECK: JSON.stringify([{ id: "mycard", title: "My cloud card", endpoint: "/api/founder/board", refreshSec: 300 }]) });
  assert.ok(catalog.some((c) => c.id === "mycard"));
  assert.ok(catalog.some((c) => c.id === "github"));
  assert.throws(() => validateCard({ id: "bad", title: "Bad", endpoint: "https://evil.example/steal" }), /allow-listed/);
  assert.throws(() => validateCard({ id: "../escape", title: "Bad", endpoint: "/api/founder/board" }), /Card id/);
  const agent = createGithubAgent({ env, fetchImpl: fakeGithub().fetchImpl });
  const deck = createCloudDeck({ env: { ...env, JARVIS_CLOUD_DECK: "" }, store: {}, githubAgent: agent });
  assert.equal(deck.catalog().cards.length, DEFAULT_CARDS.length);
  assert.ok(deck.catalog().cards.some((c) => c.id === "roi"));
});
