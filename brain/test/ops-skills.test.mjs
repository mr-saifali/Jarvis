import test from "node:test";
import assert from "node:assert/strict";
import { runOpsSkill, opsConfig, clearPendingOps, pendingOps } from "../src/skills/ops-skills.mjs";
import { runGithubSkill, clearPendingGithubWrite } from "../src/skills/github-skills.mjs";

const json = (status, body) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });

const env = {
  VERCEL_TOKEN: "vc_secret",
  SUPABASE_URL: "https://db.example",
  SUPABASE_SERVICE_ROLE_KEY: "sb_secret",
  GITHUB_TOKEN: "gh_secret",
  GITHUB_ALLOWED_REPOS: "mr-saifali/Jarvis"
};

test("production deployment status is read and secrets stay out", async () => {
  const calls = [];
  const fetchImpl = async (url, options) => {
    calls.push({ url, options });
    return json(200, { deployments: [{ state: "READY", url: "jarvis-brain-abc.vercel.app", created: 1797926513487, id: "dpl_x" }] });
  };
  const out = await runOpsSkill("vercel status", { env, fetchImpl });
  assert.match(out.summary, /Production: READY · jarvis-brain-abc\.vercel\.app/);
  assert.doesNotMatch(JSON.stringify(out), /vc_secret/);
  assert.match(calls[0].url, /teamId=team_/);
});

test("deploy asks first, then triggers once", async () => {
  clearPendingOps();
  const calls = [];
  const fetchImpl = async (url, options = {}) => {
    calls.push({ url, method: options.method || "GET" });
    return json(200, { id: "dpl_new", url: "jarvis-brain-new.vercel.app" });
  };
  const asked = await runOpsSkill("vercel deploy karo", { env, fetchImpl });
  assert.match(asked.summary, /haan/);
  assert.equal(calls.length, 0, "nothing is deployed before confirmation");
  assert.ok(pendingOps());
  const done = await runOpsSkill("haan", { env, fetchImpl });
  assert.match(done.summary, /dpl_new/);
  assert.equal(calls[0].method, "POST");
});

test("command history comes from Supabase and is trimmed", async () => {
  const fetchImpl = async () => json(200, [
    { prompt: "awaz band karo", status: "completed", result_message: "muted" }
  ]);
  const out = await runOpsSkill("supabase command history", { env, fetchImpl });
  assert.match(out.summary, /awaz band karo → completed \(muted\)/);
});

test("missing tokens are explained instead of crashing", async () => {
  const out = await runOpsSkill("vercel status", { env: {}, fetchImpl: async () => json(200, {}) });
  assert.equal(out.ok, false);
  assert.match(out.summary, /VERCEL_TOKEN/);
  const db = await runOpsSkill("supabase status", { env: {}, fetchImpl: async () => json(200, {}) });
  assert.equal(db.ok, false);
  assert.match(db.summary, /SUPABASE_URL/);
});

test("a failing run explains itself through check annotations", async () => {
  const fetchImpl = async (url) => {
    const path = String(url).replace("https://api.github.com", "");
    if (/\/actions\/runs\/777$/.test(path)) return json(200, { head_sha: "abc123", conclusion: "failure" });
    if (/check-runs\/5\/annotations/.test(path)) {
      return json(200, [{ message: "e: Unresolved reference 'Foo'" }]);
    }
    if (/check-runs/.test(path)) {
      return json(200, { check_runs: [{ id: 5, name: "build-apk", conclusion: "failure" }] });
    }
    return json(404, { message: "nope" });
  };
  const out = await runGithubSkill("github run 777 ka error kya tha", { env, fetchImpl });
  assert.match(out.summary, /build-apk: failed/);
  assert.match(out.summary, /Unresolved reference/);
});

test("code search lists file paths and needs a token", async () => {
  clearPendingGithubWrite();
  const noToken = await runGithubSkill("github search wake phrase", {
    env: { GITHUB_ALLOWED_REPOS: "mr-saifali/Jarvis" },
    fetchImpl: async () => json(200, {})
  });
  assert.equal(noToken.ok, false);
  assert.match(noToken.summary, /GITHUB_TOKEN/);

  const fetchImpl = async () => json(200, { items: [{ path: "android/.../WakePhrase.kt" }] });
  const out = await runGithubSkill("github search WakePhrase", { env, fetchImpl });
  assert.match(out.summary, /WakePhrase\.kt/);
});

test("ops config keeps sane defaults", () => {
  const config = opsConfig({});
  assert.equal(config.projectId, "prj_dpZGxaWOesWWkELv5F3ExlYandhQ");
  assert.equal(config.vercelToken, "");
});
