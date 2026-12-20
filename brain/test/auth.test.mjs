// Security regressions for owner-controlled MARCUS account auth.
// MARCUS is a single-owner personal agent: registration must never be open,
// tokens must fail closed without a strong secret, and malformed tokens must
// return 401 (never 500).
import test from "node:test";
import assert from "node:assert/strict";
import os from "node:os";
import path from "node:path";
import fs from "node:fs";
import { LocalJsonStore } from "../src/store.mjs";
import { createApiHandler } from "../api/index.mjs";

const OPERATOR = "auth-test-operator-token";
const STRONG_SECRET = "s".repeat(48);

function makeHandler() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "jarvis-auth-test-"));
  const store = new LocalJsonStore(path.join(dir, "state.json"));
  process.env.JARVIS_LOCAL_USERS_PATH = path.join(dir, "users.json");
  return {
    handler: createApiHandler(() => store),
    dir,
    cleanup() {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  };
}

function invoke(handler, { method = "GET", url = "/api/health", headers = {}, body = null } = {}) {
  return new Promise((resolve, reject) => {
    const payload = body !== null ? JSON.stringify(body) : "";
    const req = {
      method,
      url,
      headers: { "content-type": "application/json", ...headers },
      body: body ?? undefined,
      async *[Symbol.asyncIterator]() {
        if (payload) yield Buffer.from(payload);
      }
    };
    const resHeaders = {};
    const chunks = [];
    const res = {
      statusCode: 200,
      setHeader(k, v) { resHeaders[k.toLowerCase()] = v; },
      end(chunk) {
        if (chunk) chunks.push(typeof chunk === "string" ? Buffer.from(chunk) : chunk);
        const text = Buffer.concat(chunks).toString("utf8");
        let data = null;
        try { data = text ? JSON.parse(text) : null; } catch { data = text; }
        resolve({ status: this.statusCode, headers: resHeaders, data });
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });
}

function restoreEnv(original) {
  for (const [key, value] of Object.entries(original)) {
    if (value === undefined) delete process.env[key];
    else process.env[key] = value;
  }
}

test("registration is closed to anonymous callers by default", async () => {
  const original = {
    JARVIS_AUTH_SECRET: process.env.JARVIS_AUTH_SECRET,
    JARVIS_REGISTRATION_CODE: process.env.JARVIS_REGISTRATION_CODE,
    JARVIS_OPERATOR_TOKEN: process.env.JARVIS_OPERATOR_TOKEN
  };
  process.env.JARVIS_AUTH_SECRET = STRONG_SECRET;
  process.env.JARVIS_OPERATOR_TOKEN = OPERATOR;
  delete process.env.JARVIS_REGISTRATION_CODE;
  const { handler, cleanup } = makeHandler();
  try {
    const res = await invoke(handler, {
      method: "POST",
      url: "/api/auth/register",
      body: { email: "attacker@evil.test", password: "password123" }
    });
    assert.equal(res.status, 403);
    assert.equal(res.data.ok, false);
  } finally {
    restoreEnv(original);
    cleanup();
  }
});

test("invite code registration works only with the exact JARVIS_REGISTRATION_CODE", async () => {
  const original = {
    JARVIS_AUTH_SECRET: process.env.JARVIS_AUTH_SECRET,
    JARVIS_REGISTRATION_CODE: process.env.JARVIS_REGISTRATION_CODE,
    JARVIS_OPERATOR_TOKEN: process.env.JARVIS_OPERATOR_TOKEN
  };
  process.env.JARVIS_AUTH_SECRET = STRONG_SECRET;
  process.env.JARVIS_OPERATOR_TOKEN = OPERATOR;
  process.env.JARVIS_REGISTRATION_CODE = "owner-invite-42";
  const { handler, cleanup } = makeHandler();
  try {
    const wrong = await invoke(handler, {
      method: "POST",
      url: "/api/auth/register",
      body: { email: "wrong@evil.test", password: "password123", inviteCode: "nope" }
    });
    assert.equal(wrong.status, 403);

    const ok = await invoke(handler, {
      method: "POST",
      url: "/api/auth/register",
      body: { email: "owner@example.com", password: "password123", inviteCode: "owner-invite-42" }
    });
    assert.equal(ok.status, 201);
    assert.ok(ok.data.token);
  } finally {
    restoreEnv(original);
    cleanup();
  }
});

test("operator token registration works without an invite code", async () => {
  const original = {
    JARVIS_AUTH_SECRET: process.env.JARVIS_AUTH_SECRET,
    JARVIS_REGISTRATION_CODE: process.env.JARVIS_REGISTRATION_CODE,
    JARVIS_OPERATOR_TOKEN: process.env.JARVIS_OPERATOR_TOKEN
  };
  process.env.JARVIS_AUTH_SECRET = STRONG_SECRET;
  process.env.JARVIS_OPERATOR_TOKEN = OPERATOR;
  delete process.env.JARVIS_REGISTRATION_CODE;
  const { handler, cleanup } = makeHandler();
  try {
    const res = await invoke(handler, {
      method: "POST",
      url: "/api/auth/register",
      headers: { authorization: `Bearer ${OPERATOR}` },
      body: { email: "owner@example.com", password: "password123" }
    });
    assert.equal(res.status, 201);
  } finally {
    restoreEnv(original);
    cleanup();
  }
});

test("account auth fails closed when JARVIS_AUTH_SECRET is missing or too short", async () => {
  const original = {
    JARVIS_AUTH_SECRET: process.env.JARVIS_AUTH_SECRET,
    JARVIS_REGISTRATION_CODE: process.env.JARVIS_REGISTRATION_CODE,
    JARVIS_OPERATOR_TOKEN: process.env.JARVIS_OPERATOR_TOKEN
  };
  process.env.JARVIS_OPERATOR_TOKEN = OPERATOR;
  delete process.env.JARVIS_REGISTRATION_CODE;
  const { handler, cleanup } = makeHandler();
  try {
    delete process.env.JARVIS_AUTH_SECRET;
    const missing = await invoke(handler, {
      method: "POST",
      url: "/api/auth/register",
      headers: { authorization: `Bearer ${OPERATOR}` },
      body: { email: "short@example.com", password: "password123" }
    });
    assert.equal(missing.status, 503);

    process.env.JARVIS_AUTH_SECRET = "too-short";
    const short = await invoke(handler, {
      method: "POST",
      url: "/api/auth/login",
      body: { email: "short@example.com", password: "password123" }
    });
    assert.equal(short.status, 503);
  } finally {
    restoreEnv(original);
    cleanup();
  }
});

test("legacy hardcoded default secret can no longer forge operator access", async () => {
  const original = {
    JARVIS_AUTH_SECRET: process.env.JARVIS_AUTH_SECRET,
    JARVIS_OPERATOR_TOKEN: process.env.JARVIS_OPERATOR_TOKEN
  };
  delete process.env.JARVIS_AUTH_SECRET;
  process.env.JARVIS_OPERATOR_TOKEN = OPERATOR;
  const { handler, cleanup } = makeHandler();
  try {
    const crypto = await import("node:crypto");
    const legacySecret = "jarvis-auth-secret-change-in-production";
    const payload = { uid: "usr_forged", iat: Date.now(), exp: Date.now() + 86400000 };
    const data = Buffer.from(JSON.stringify(payload)).toString("base64url");
    const sig = crypto.createHmac("sha256", legacySecret).update(data).digest("base64url");
    const res = await invoke(handler, {
      url: "/api/state",
      headers: { authorization: `Bearer ${data}.${sig}` }
    });
    assert.equal(res.status, 401);
  } finally {
    restoreEnv(original);
    cleanup();
  }
});

test("malformed bearer tokens return 401 instead of crashing with 500", async () => {
  const original = {
    JARVIS_AUTH_SECRET: process.env.JARVIS_AUTH_SECRET,
    JARVIS_OPERATOR_TOKEN: process.env.JARVIS_OPERATOR_TOKEN
  };
  process.env.JARVIS_AUTH_SECRET = STRONG_SECRET;
  process.env.JARVIS_OPERATOR_TOKEN = OPERATOR;
  const { handler, cleanup } = makeHandler();
  try {
    for (const token of ["a.b", "onlydata", "eyJ.toolongsignaturetoolongsignature", "....", "a.b.c"]) {
      const res = await invoke(handler, {
        url: "/api/state",
        headers: { authorization: `Bearer ${token}` }
      });
      assert.equal(res.status, 401, `token ${token} must be rejected with 401`);
    }
  } finally {
    restoreEnv(original);
    cleanup();
  }
});

test("login issues a working account token and rejects wrong passwords", async () => {
  const original = {
    JARVIS_AUTH_SECRET: process.env.JARVIS_AUTH_SECRET,
    JARVIS_REGISTRATION_CODE: process.env.JARVIS_REGISTRATION_CODE,
    JARVIS_OPERATOR_TOKEN: process.env.JARVIS_OPERATOR_TOKEN
  };
  process.env.JARVIS_AUTH_SECRET = STRONG_SECRET;
  process.env.JARVIS_OPERATOR_TOKEN = OPERATOR;
  process.env.JARVIS_REGISTRATION_CODE = "invite-code-xyz";
  const { handler, cleanup } = makeHandler();
  try {
    const reg = await invoke(handler, {
      method: "POST",
      url: "/api/auth/register",
      body: { email: "owner@example.com", password: "password123", inviteCode: "invite-code-xyz" }
    });
    assert.equal(reg.status, 201);

    const badLogin = await invoke(handler, {
      method: "POST",
      url: "/api/auth/login",
      body: { email: "owner@example.com", password: "wrong-password" }
    });
    assert.equal(badLogin.status, 401);

    const login = await invoke(handler, {
      method: "POST",
      url: "/api/auth/login",
      body: { email: "owner@example.com", password: "password123" }
    });
    assert.equal(login.status, 200);
    assert.ok(login.data.token);

    const me = await invoke(handler, {
      url: "/api/auth/me",
      headers: { authorization: `Bearer ${login.data.token}` }
    });
    assert.equal(me.status, 200);
    assert.equal(me.data.user.email, "owner@example.com");
  } finally {
    restoreEnv(original);
    cleanup();
  }
});
