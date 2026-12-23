import test from "node:test";
import assert from "node:assert/strict";
import { runRunnerSkill, clearPendingRunner } from "../src/skills/runner-skills.mjs";

const json = (status, body) => new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const text = (status, body) => new Response(body, { status });
const env = { GITHUB_TOKEN: "gh_x", GITHUB_ALLOWED_REPOS: "mr-saifali/Jarvis" };

test("sandbox commands need a confirmation, then dispatch the runner workflow", async () => {
  clearPendingRunner();
  const calls = [];
  const fetchImpl = async (url, options = {}) => {
    calls.push({ url, method: options.method || "GET", body: options.body ? JSON.parse(options.body) : null });
    return new Response(null, { status: 204 });
  };
  const asked = await runRunnerSkill("sandbox me npm test chalao", { env, fetchImpl });
  assert.match(asked.summary, /haan/);
  assert.equal(calls.length, 0, "nothing runs before the confirmation");
  const done = await runRunnerSkill("haan", { env, fetchImpl });
  assert.match(done.summary, /Sandbox start/);
  assert.match(calls[0].url, /marcus-run\.yml\/dispatches/);
  assert.match(calls[0].body.inputs.command, /npm test/);
});

test("test run reports jobs and the error tail", async () => {
  const fetchImpl = async (url) => {
    const path = String(url).replace("https://api.github.com", "");
    if (/\/actions\/runs\/999$/.test(path)) return json(200, { name: "Build Marcus Android APK", status: "completed", conclusion: "failure" });
    if (/\/actions\/runs\/999\/jobs$/.test(path)) {
      return json(200, { jobs: [{ name: "build-apk", conclusion: "failure" }, { name: "test-brain", conclusion: "success" }] });
    }
    if (/\/actions\/runs\/999\/logs$/.test(path)) {
      return text(200, "line ok\nnot ok 1 - something failed\nerror: boom\n");
    }
    return json(404, { message: "nope" });
  };
  const out = await runRunnerSkill("sandbox run 999 result", { env, fetchImpl });
  assert.match(out.summary, /build-apk = failure/);
  assert.match(out.summary, /test-brain = success/);
  assert.match(out.summary, /boom/);
});

test("free image generation returns a URL without any key", async () => {
  const out = await runRunnerSkill("image banao a calm anime boy with violet sky", { env, fetchImpl: async () => json(500, {}) });
  assert.match(out.summary, /image\.pollinations\.ai\/prompt\//);
  assert.match(out.summary, /violet/);
});

test("missing token is explained and unrelated text is ignored", async () => {
  const missing = await runRunnerSkill("sandbox me ls chalao", { env: { GITHUB_ALLOWED_REPOS: "mr-saifali/Jarvis" }, fetchImpl: async () => json(200, {}) });
  assert.equal(missing.ok, false);
  assert.match(missing.summary, /GITHUB_TOKEN/);
  assert.equal(await runRunnerSkill("aaj mausam kaisa hai", { env }), null);
});

test("test runs also ask first", async () => {
  clearPendingRunner();
  const calls = [];
  const fetchImpl = async (url, options = {}) => {
    calls.push(url);
    return new Response(null, { status: 204 });
  };
  const asked = await runRunnerSkill("test chalao", { env, fetchImpl });
  assert.match(asked.summary, /build-apk\.yml/);
  assert.equal(calls.length, 0);
  await runRunnerSkill("haan", { env, fetchImpl });
  assert.match(calls[0], /build-apk\.yml\/dispatches/);
});
