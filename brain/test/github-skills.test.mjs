import test from "node:test";
import assert from "node:assert/strict";
import { runGithubSkill, githubConfig, clearPendingGithubWrite, pendingGithubWrite } from "../src/skills/github-skills.mjs";

const json = (status, body) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

function fakeFetch(routes) {
  const calls = [];
  const impl = async (url, options = {}) => {
    const method = options.method || "GET";
    calls.push({ url, method, body: options.body ? JSON.parse(options.body) : null, headers: options.headers || {} });
    const path = String(url).replace("https://api.github.com", "");
    for (const [pattern, handler] of routes) {
      if (method === pattern.method && path.match(pattern.path)) return handler(path, options);
    }
    return json(404, { message: `no route ${method} ${path}` });
  };
  impl.calls = calls;
  return impl;
}

const env = { GITHUB_TOKEN: "ghp_secret_token", GITHUB_ALLOWED_REPOS: "mr-saifali/Jarvis" };

test("CI status is read without any token", async () => {
  const fetchImpl = fakeFetch([[
    { method: "GET", path: /\/actions\/runs/ },
    () => json(200, { workflow_runs: [{ name: "Build", head_branch: "main", status: "completed", conclusion: "success", head_sha: "abcdef1234" }] })
  ]]);
  const out = await runGithubSkill("github CI status kya hai", { env: { GITHUB_ALLOWED_REPOS: "mr-saifali/Jarvis" }, fetchImpl });
  assert.match(out.summary, /Build · main · success · abcdef1/);
  assert.equal(fetchImpl.calls[0].headers.Authorization, undefined);
});

test("latest APK link comes from the release", async () => {
  const fetchImpl = fakeFetch([[
    { method: "GET", path: /releases\/tags\/latest/ },
    () => json(200, {
      tag_name: "latest",
      assets: [
        { name: "jarvis-agent.apk", size: 2048, browser_download_url: "https://example/jarvis-agent.apk" },
        { name: "jarvis-agent-3.13.1.apk", size: 2048, browser_download_url: "https://example/3.13.1.apk" }
      ]
    })
  ]]);
  const out = await runGithubSkill("latest apk link", { env, fetchImpl });
  assert.match(out.summary, /jarvis-agent-3\.13\.1\.apk/);
});

test("a repo outside the allowlist is refused before any network call", async () => {
  const fetchImpl = fakeFetch([]);
  const out = await runGithubSkill("merge pr 5 in other/repo", { env, fetchImpl });
  assert.equal(out.ok, false);
  assert.match(out.summary, /allowlist/);
  assert.equal(fetchImpl.calls.length, 0);
});

test("merging needs a token and then an explicit haan", async () => {
  clearPendingGithubWrite();
  const noToken = fakeFetch([]);
  const refused = await runGithubSkill("merge pr 78", { env: { GITHUB_ALLOWED_REPOS: "mr-saifali/Jarvis" }, fetchImpl: noToken });
  assert.equal(refused.ok, false);
  assert.match(refused.summary, /GITHUB_TOKEN/);
  assert.equal(noToken.calls.length, 0);

  const fetchImpl = fakeFetch([[
    { method: "PUT", path: /\/pulls\/78\/merge/ },
    () => json(200, { merged: true, sha: "abcdef123456" })
  ]]);
  const asked = await runGithubSkill("merge pr 78", { env, fetchImpl });
  assert.match(asked.summary, /merge karunga/);
  assert.match(asked.summary, /haan/);
  assert.equal(fetchImpl.calls.length, 0, "nothing is merged before the confirmation");
  assert.ok(pendingGithubWrite());

  const done = await runGithubSkill("haan", { env, fetchImpl });
  assert.match(done.summary, /merge ho gaya/);
  assert.equal(fetchImpl.calls[0].method, "PUT");
  assert.equal(fetchImpl.calls[0].body.merge_method, "merge");
  assert.equal(pendingGithubWrite(), null);
});

test("a pending write expires and cancel clears it", async () => {
  clearPendingGithubWrite();
  const fetchImpl = fakeFetch([]);
  const asked = await runGithubSkill("build apk", { env, fetchImpl });
  assert.match(asked.summary, /apk/i);
  const cancelled = await runGithubSkill("nahi", { env, fetchImpl });
  assert.match(cancelled.summary, /cancel/);
  assert.equal(pendingGithubWrite(), null);
});

test("the token never appears in a summary", async () => {
  const fetchImpl = fakeFetch([[
    { method: "GET", path: /\/pulls\/12$/ },
    () => json(200, { number: 12, title: "Fix", state: "open", head: { ref: "feat", sha: "abc1234" }, base: { ref: "main" }, mergeable: true })
  ]]);
  const out = await runGithubSkill("pr 12 dekho", { env, fetchImpl });
  assert.doesNotMatch(JSON.stringify(out), /ghp_secret_token/);
  assert.match(out.summary, /PR #12: Fix/);
});

test("unrelated messages are left to the normal path", async () => {
  const out = await runGithubSkill("aaj mausam kaisa hai", { env, fetchImpl: fakeFetch([]) });
  assert.equal(out, null);
});

test("config defaults to the Jarvis repo", () => {
  const config = githubConfig({});
  assert.deepEqual(config.repos, ["mr-saifali/Jarvis"]);
  assert.equal(config.token, "");
});
