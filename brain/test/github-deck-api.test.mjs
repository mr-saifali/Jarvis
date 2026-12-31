import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { createApiHandler } from "../api/index.mjs";
import { LocalJsonStore } from "../src/store.mjs";

const TOKEN = "ab".repeat(32);

function invoke(handler, { method = "GET", url, token = null, body = null }) {
  return new Promise((resolve, reject) => {
    const req = {
      method,
      url,
      headers: {
        "content-type": "application/json",
        ...(token ? { "x-jarvis-token": token } : {})
      },
      ...(body === null ? {} : { body })
    };
    const res = {
      statusCode: 200,
      setHeader() {},
      end(chunk) {
        try { resolve({ status: this.statusCode, data: JSON.parse(chunk || "{}") }); }
        catch (error) { reject(error); }
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });
}

function stubGithubFetch(url) {
  const u = String(url?.url || url || "");
  const ok = (data) => Promise.resolve({
    ok: true,
    status: 200,
    headers: { get: () => "application/vnd.github+json" },
    json: () => Promise.resolve(data),
    text: () => Promise.resolve(JSON.stringify(data))
  });
  if (u.includes("/pulls")) return ok([{ number: 100, title: "v4.9.0", state: "open", head: { ref: "arena/marcus-test" }, base: { ref: "main" }, mergeable: true }]);
  return ok({});
}

function fixture(t, githubEnv) {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-github-deck-api-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const previousTokens = process.env.JARVIS_DEVICE_TOKENS;
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ "android-saif": TOKEN });
  t.after(() => {
    if (previousTokens === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
    else process.env.JARVIS_DEVICE_TOKENS = previousTokens;
  });
  return createApiHandler(() => new LocalJsonStore(path.join(dir, "state.json")), { githubEnv, githubFetch: stubGithubFetch });
}

test("paired phone can reach GitHub status, PRs and Cloud Deck with X-Jarvis-Token only", async (t) => {
  const handler = fixture(t, {
    JARVIS_GITHUB_TOKEN: "ghp_dummy_for_test",
    JARVIS_GITHUB_REPO: "mr-saifali/Jarvis"
  });

  const denied = await invoke(handler, { url: "/api/github/status" });
  assert.equal(denied.status, 401);

  const status = await invoke(handler, { url: "/api/github/status", token: TOKEN });
  assert.equal(status.status, 200);
  assert.equal(status.data.configured, true);
  assert.equal(status.data.repo, "mr-saifali/Jarvis");

  const catalog = await invoke(handler, { url: "/api/deck", token: TOKEN });
  assert.equal(catalog.status, 200);
  assert.ok(Array.isArray(catalog.data.cards));
  assert.ok(catalog.data.cards.some((c) => c.id === "github"));

  const data = await invoke(handler, { url: "/api/deck/data?id=github", token: TOKEN });
  assert.equal(data.status, 200);
  assert.equal(data.data.ok, true);
});

test("Cloud Deck data allows only allowlisted endpoints and never leaks a token", async (t) => {
  const handler = fixture(t, {
    JARVIS_GITHUB_TOKEN: "ghp_dummy_for_test",
    JARVIS_GITHUB_REPO: "mr-saifali/Jarvis"
  });
  const bad = await invoke(handler, { url: "/api/deck/data?id=evil&endpoint=%2Fapi%2Fgithub%2Fcommit", token: TOKEN });
  assert.notEqual(bad.status, 200);
  assert.ok(!JSON.stringify(bad.data).includes("ghp_dummy_for_test"));
});

test("GitHub writes still require explicit Allow confirmation", async (t) => {
  const calls = [];
  const handler = fixture(t, {
    JARVIS_GITHUB_TOKEN: "ghp_dummy_for_test",
    JARVIS_GITHUB_REPO: "mr-saifali/Jarvis"
  });
  const res = await invoke(handler, {
    method: "POST",
    url: "/api/github/merge",
    token: TOKEN,
    body: {
      number: 100,
      confirmation: "GITHUB_MERGE",
      approval: false,
      deviceId: "android-saif"
    }
  });
  assert.notEqual(res.status, 200);
  assert.equal(calls.length, 0);
});
