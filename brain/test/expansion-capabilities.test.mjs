import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import {
  EXPANSION_STATUSES,
  getExpansionCapabilities,
  expansionCapabilitySummary,
  validateExpansionCatalog
} from "../src/capabilities/expansion.mjs";
import { createApiHandler } from "../api/index.mjs";
import { LocalJsonStore } from "../src/store.mjs";

const byId = (capabilities, id) => capabilities.find((capability) => capability.id === id);

test("expansion matrix separates implementation, configuration, and trusted proof", () => {
  const env = {
    GEMINI_API_KEY: "gemini-secret-value",
    JARVIS_DOCKER_ALLOW_SANDBOX: "true",
    JARVIS_DOCKER_SOCKET: "/tmp/expansion-test.sock",
    JARVIS_SANDBOX_PROVIDER: "docker",
    GOOGLE_SEARCH_API_KEY: "search-secret-value",
    GOOGLE_SEARCH_ENGINE_ID: "search-cx"
  };
  const capabilities = getExpansionCapabilities({ env });
  assert.deepEqual(validateExpansionCatalog(capabilities), []);
  assert.equal(byId(capabilities, "web_search_full").status, EXPANSION_STATUSES.SETUP_REQUIRED);
  assert.equal(byId(capabilities, "web_search_full").configurationPresent, true);
  assert.equal(byId(capabilities, "web_search_full").implemented, false);
  assert.equal(byId(capabilities, "image_generation").status, EXPANSION_STATUSES.SETUP_REQUIRED);
  assert.deepEqual(byId(capabilities, "image_generation").missingEnvNames, ["GEMINI_IMAGE_MODEL"]);
  assert.equal(byId(capabilities, "terminal_one_shot").status, EXPANSION_STATUSES.LIMITED);
  assert.equal(byId(capabilities, "terminal_one_shot").verified, false);
  assert.equal(byId(capabilities, "terminal_persistent_pty").status, EXPANSION_STATUSES.SETUP_REQUIRED);
  assert.equal(byId(capabilities, "terminal_persistent_pty").implemented, true);
  assert.equal(byId(capabilities, "voice_native").configurationPresent, null);
  assert.equal(JSON.stringify(capabilities).includes("gemini-secret-value"), false);
  assert.equal(JSON.stringify(capabilities).includes("search-secret-value"), false);
  assert.equal(byId(capabilities, "code_intelligence").implemented, true);
  assert.equal(byId(capabilities, "code_intelligence").status, EXPANSION_STATUSES.SETUP_REQUIRED);
  const codeConfigured = getExpansionCapabilities({
    env: {
      ...env,
      JARVIS_CODE_INTELLIGENCE: "true",
      JARVIS_CODE_ROOT: "/srv/jarvis-repository",
      JARVIS_CODE_OWNERS: "device:test"
    }
  });
  assert.equal(byId(codeConfigured, "code_intelligence").configurationPresent, true);
  assert.equal(byId(codeConfigured, "code_intelligence").verified, false);
  const codeDisabled = getExpansionCapabilities({
    env: { ...env, JARVIS_CODE_INTELLIGENCE: "false", JARVIS_CODE_ROOT: "/srv/jarvis-repository", JARVIS_CODE_OWNERS: "device:test" }
  });
  assert.equal(byId(codeDisabled, "code_intelligence").configurationPresent, false);
  assert.equal(byId(codeDisabled, "code_intelligence").missingEnvNames.includes("JARVIS_CODE_INTELLIGENCE"), true);

  const noProof = getExpansionCapabilities({
    env,
    verification: { web_page_fetch: { verified: true } }
  });
  assert.equal(byId(noProof, "web_page_fetch").status, EXPANSION_STATUSES.LIMITED);
  assert.equal(byId(noProof, "web_page_fetch").verified, false);

  const verified = getExpansionCapabilities({
    env,
    verification: {
      web_page_fetch: { verified: true, proof: "test-receipt-001" },
      web_search_full: { verified: true, proof: "must-not-mark-unimplemented-ready" }
    }
  });
  assert.equal(byId(verified, "web_page_fetch").status, EXPANSION_STATUSES.READY_VERIFIED);
  assert.equal(byId(verified, "web_page_fetch").proof, "test-receipt-001");
  assert.equal(byId(verified, "web_search_full").status, EXPANSION_STATUSES.SETUP_REQUIRED);
  assert.equal(byId(verified, "web_search_full").verified, false);
  assert.deepEqual(validateExpansionCatalog(verified), []);
  assert.equal(expansionCapabilitySummary(verified).verified, 1);
});

test("missing provider configuration cannot inherit a ready status", () => {
  const capabilities = getExpansionCapabilities({ env: {} });
  assert.equal(byId(capabilities, "terminal_one_shot").status, EXPANSION_STATUSES.SETUP_REQUIRED);
  assert.equal(byId(capabilities, "perception_and_proactive").status, EXPANSION_STATUSES.SETUP_REQUIRED);
  assert.equal(byId(capabilities, "web_page_fetch").status, EXPANSION_STATUSES.LIMITED);
  assert.equal(byId(capabilities, "voice_native").status, EXPANSION_STATUSES.LIMITED);
});

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-expansion-api-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const store = new LocalJsonStore(path.join(dir, "state.json"));
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ "android-expansion": "ab".repeat(32) });
  t.after(() => {
    if (previous === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
    else process.env.JARVIS_DEVICE_TOKENS = previous;
  });
  return store;
}

function invoke(handler, { url, token = null }) {
  return new Promise((resolve, reject) => {
    const req = {
      method: "GET",
      url,
      headers: token ? { "x-jarvis-token": token } : {}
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

test("expansion endpoint requires identity and ignores request-supplied verification", async (t) => {
  const store = fixture(t);
  const handler = createApiHandler(() => store, {
    capabilityEnv: { GEMINI_API_KEY: "server-only-secret" },
    capabilityVerification: {}
  });
  const anonymous = await invoke(handler, { url: "/api/capabilities/expansion" });
  assert.equal(anonymous.status, 401);

  const response = await invoke(handler, {
    url: "/api/capabilities/expansion?verified=true&proof=fake",
    token: "ab".repeat(32)
  });
  assert.equal(response.status, 200);
  assert.equal(response.data.ok, true);
  assert.equal(response.data.summary.verified, 0);
  assert.equal(response.data.capabilities.find((capability) => capability.id === "image_generation").verified, false);
  assert.equal(JSON.stringify(response.data).includes("server-only-secret"), false);
});
