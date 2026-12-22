import test from "node:test";
import assert from "node:assert/strict";
import os from "node:os";
import path from "node:path";
import fs from "node:fs";
import { LocalJsonStore } from "../src/store.mjs";
import { createApiHandler } from "../api/index.mjs";
import { candidateNudges } from "../src/proactive/goals.mjs";
import { listSkillManifests, isSafePublicUrl } from "../src/skills/registry.mjs";
import { AgentLoop } from "../src/agent/agent-loop.mjs";
import { SafetyGuard, SAFETY_LEVELS } from "../src/agent/safety-guard.mjs";
import { evaluateRules } from "../src/engine.mjs";
import { stripWakeWord } from "../src/marcus-request.mjs";
import { ABILITY_CATALOG, validateAbilityCatalog } from "../src/abilities/catalog.mjs";
import { PERSONALITY_INSTRUCTION, handlePersonaRequest, sanitizeOperatorProfile } from "../src/persona/marcus-persona.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

const restoreRemoteRequests = enableRemoteRequestsForTests();
test.after(restoreRemoteRequests);

process.env.JARVIS_OPERATOR_TOKEN = "test-operator";
process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ "pixel-real": "test-device", "pixel-other": "other-device" });

function invokeHandler(handler, { method = "GET", url = "/api/health", headers = { authorization: "Bearer test-operator" }, body = null } = {}) {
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
      setHeader(k, v) {
        resHeaders[k.toLowerCase()] = v;
      },
      end(chunk) {
        if (chunk) chunks.push(typeof chunk === "string" ? Buffer.from(chunk) : chunk);
        try {
          resolve({ status: this.statusCode, headers: resHeaders, data: JSON.parse(Buffer.concat(chunks).toString("utf8") || "{}") });
        } catch (err) {
          reject(err);
        }
      }
    };
    Promise.resolve(handler(req, res)).catch(reject);
  });
}

function fixture(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "marcus-x-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return new LocalJsonStore(path.join(dir, "state.json"));
}

test("Marcus is the only accepted wake word and retired forms cannot queue actions", async t => {
  assert.equal(stripWakeWord("Hey Marcus, status report"), "status report");
  assert.equal(stripWakeWord("Marcus suno: status report"), "status report");
  assert.equal(stripWakeWord("open WhatsApp"), "open WhatsApp");
  assert.equal(stripWakeWord("Hey Jarvis, status report"), "");
  assert.equal(stripWakeWord("J.A.R.V.I.S., status report"), "");

  const store = fixture(t);
  const handler = createApiHandler(() => store);
  const res = await invokeHandler(handler, {
    method: "POST",
    url: "/api/command",
    body: { prompt: "Jarvis, open WhatsApp", deviceId: "sim-pixel-9" }
  });
  assert.equal(res.status, 400);
  assert.equal((await store.listCommands()).length, 0);
});

test("/api/models reports masked providers and budget status", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  const original = process.env.ANTHROPIC_API_KEY;
  try {
    process.env.ANTHROPIC_API_KEY = "sk-ant-test-1234";
    process.env.JARVIS_LLM_SMART_MODEL = "anthropic:claude-test";
    const res = await invokeHandler(handler, { url: "/api/models" });
    assert.equal(res.status, 200);
    assert.equal(res.data.config.enabled, true);
    assert.match(res.data.config.providers.anthropic.apiKey, /••••/);
    assert.equal(res.data.config.providers.anthropic.apiKey.includes("test-1234"), false);
    assert.equal(res.data.budget.ok, true);
  } finally {
    if (original) process.env.ANTHROPIC_API_KEY = original;
    else delete process.env.ANTHROPIC_API_KEY;
  }
});

test("Memory endpoints remember, list and forget", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  const saved = await invokeHandler(handler, { method: "POST", url: "/api/memory", body: { text: "yaad rakho: meri meeting kal 3 baje hai" } });
  assert.equal(saved.status, 200);
  assert.equal(saved.data.remembered.length, 1);
  const list = await invokeHandler(handler, { url: "/api/memory" });
  assert.equal(list.data.memories.length, 1);
  const del = await invokeHandler(handler, { method: "DELETE", url: "/api/memory", body: { query: "meeting" } });
  assert.equal(del.data.deleted, 1);
  assert.equal((await store.listMemories()).length, 0);
});

test("Device memory routes stay scoped and require explicit owned deletes", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  const previousTokens = process.env.JARVIS_DEVICE_TOKENS;
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({
    "pixel-real": "test-device",
    "pixel-other": "other-device"
  });
  t.after(() => { process.env.JARVIS_DEVICE_TOKENS = previousTokens; });
  for (const key of ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"]) delete process.env[key];
  const realHeaders = { "x-jarvis-token": "test-device" };
  const otherHeaders = { "x-jarvis-token": "other-device" };

  await store.createMemory({ id: "mem-real", kind: "fact", text: "real only", device_id: "pixel-real" });
  await store.createMemory({ id: "mem-other", kind: "fact", text: "other only", device_id: "pixel-other" });
  await store.upsertProfile({ id: "global-profile", subject: "user", predicate: "role", object: "operator" });

  const realList = await invokeHandler(handler, { url: "/api/memory", headers: realHeaders });
  assert.equal(realList.status, 200);
  assert.deepEqual(realList.data.memories.map((memory) => memory.id), ["mem-real"]);
  assert.equal(realList.data.summary.total, 1);
  assert.equal(realList.data.summary.profiles, 0);
  const otherList = await invokeHandler(handler, { url: "/api/memory", headers: otherHeaders });
  assert.deepEqual(otherList.data.memories.map((memory) => memory.id), ["mem-other"]);

  const crossDelete = await invokeHandler(handler, {
    method: "DELETE",
    url: "/api/memory?id=mem-other",
    headers: realHeaders
  });
  assert.equal(crossDelete.status, 404);
  assert.ok(await store.getMemory("mem-other"));

  const broadDelete = await invokeHandler(handler, {
    method: "DELETE",
    url: "/api/memory?all=true",
    headers: realHeaders
  });
  assert.equal(broadDelete.status, 400);
  assert.ok(await store.getMemory("mem-real"));

  const deleted = await invokeHandler(handler, {
    method: "DELETE",
    url: "/api/memory?id=mem-real",
    headers: realHeaders
  });
  assert.equal(deleted.status, 200);
  assert.equal(deleted.data.deleted, 1);
  assert.equal(await store.getMemory("mem-real"), null);
  assert.ok(await store.getMemory("mem-other"));

  const text = "yaad rakho: meri meeting kal 3 baje hai";
  const otherAdd = await invokeHandler(handler, {
    method: "POST",
    url: "/api/memory",
    headers: otherHeaders,
    body: { text }
  });
  const realAdd = await invokeHandler(handler, {
    method: "POST",
    url: "/api/memory",
    headers: realHeaders,
    body: { text }
  });
  assert.equal(otherAdd.status, 200);
  assert.equal(realAdd.status, 200);
  assert.equal(otherAdd.data.remembered.length, 1);
  assert.equal(realAdd.data.remembered.length, 1);
  const otherId = otherAdd.data.remembered[0].id;
  const realId = realAdd.data.remembered[0].id;
  assert.notEqual(otherId, realId);
  assert.ok(await store.getMemory(otherId), "same-text add must not delete another device's memory");
  assert.ok(await store.getMemory(realId));
});

test("Supabase memory scope and delete results stay truthful", async t => {
  const http = await import("node:http");
  const { SupabaseRestStore } = await import("../src/store.mjs");
  const requests = [];
  const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, "http://127.0.0.1");
    requests.push({ method: req.method, url: req.url });
    res.setHeader("Content-Type", "application/json");
    if (url.pathname !== "/rest/v1/jarvis_memories") {
      res.statusCode = 404;
      return res.end(JSON.stringify({ message: "not found" }));
    }
    if (url.searchParams.get("id") === "eq.mem-error") {
      res.statusCode = 500;
      return res.end(JSON.stringify({ message: "backend failed" }));
    }
    if (req.method === "DELETE") {
      const deleted = url.searchParams.get("id") === "eq.mem-real";
      return res.end(JSON.stringify(deleted ? [{ id: "mem-real" }] : []));
    }
    return res.end(JSON.stringify([{
      id: "mem-real",
      kind: "fact",
      text: "real only",
      device_id: "pixel-real",
      created_at: new Date().toISOString()
    }]));
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  t.after(() => server.close());
  const store = new SupabaseRestStore(`http://127.0.0.1:${server.address().port}`, "mock-key");

  const rows = await store.listMemories(100, "pixel-real");
  assert.equal(rows.length, 1);
  const listRequest = requests.find((request) => request.method === "GET");
  const listUrl = new URL(listRequest.url, "http://127.0.0.1");
  assert.equal(listUrl.searchParams.get("device_id"), "eq.pixel-real");
  assert.equal(await store.deleteMemory("mem-real"), true);
  assert.equal(await store.deleteMemory("mem-missing"), false);
  await assert.rejects(store.getMemory("mem-error"), /500/);
  await assert.rejects(store.deleteMemory("mem-error"), /500/);
});

test("Chat falls back gracefully without a model", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  for (const key of ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"]) delete process.env[key];
  const res = await invokeHandler(handler, { method: "POST", url: "/api/chat/session", body: { message: "What is photosynthesis?" } });
  assert.equal(res.status, 200);
  assert.equal(res.data.modelUsed, false);
  assert.match(res.data.reply, /configured nahi/i);
  assert.ok(res.data.sessionId);
});

test("Local MARCUS persona answers persist without claiming model use", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  for (const key of ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"]) delete process.env[key];

  const greeting = await invokeHandler(handler, {
    method: "POST",
    url: "/api/chat/session",
    body: { message: "Hey Marcus" }
  });
  assert.equal(greeting.status, 200);
  assert.equal(greeting.data.direct, true);
  assert.equal(greeting.data.modelUsed, false);
  assert.match(greeting.data.reply, /Marcus is ready/i);
  assert.doesNotMatch(greeting.data.reply, /call sign/i);
  const session = await store.getSession(greeting.data.sessionId);
  assert.equal(session.messages.length, 2);
  assert.equal(session.messages[0].content, "Hey Marcus");

  const followUp = await invokeHandler(handler, {
    method: "POST",
    url: "/api/chat/session",
    body: { message: "status report", sessionId: greeting.data.sessionId }
  });
  assert.equal(followUp.status, 200);
  assert.equal(followUp.data.modelUsed, false);
  assert.match(followUp.data.reply, /Simulator telemetry: battery 78%/);
  assert.match(followUp.data.reply, /No settings were changed/);
  assert.equal((await store.getSession(greeting.data.sessionId)).messages.length, 4);
});

test("Brain persona uses neutral defaults and refuses to activate a Stark mode", () => {
  const profile = sanitizeOperatorProfile({});
  assert.deepEqual(profile, {
    name: "Operator", callSign: "", title: "Personal assistant", language: "en-IN"
  });
  const greeting = handlePersonaRequest({ prompt: "hello", operator: profile });
  assert.match(greeting.summary, /my lord/);
  assert.doesNotMatch(greeting.summary, /ALPHA|call sign|Sir/i);

  const refusal = handlePersonaRequest({ prompt: "stark mode", operator: profile });
  assert.match(refusal.summary, /No special mode was activated/);
  assert.doesNotMatch(refusal.summary, /HUD active|Stark-style|Stark Industries/i);
});

test("Enriched MARCUS persona keeps the chief-of-staff voice and honest receipts", () => {
  const instruction = PERSONALITY_INSTRUCTION;
  assert.match(instruction, /my lord/);
  assert.match(instruction, /Never claim an action succeeded without a real receipt/);
  assert.match(instruction, /Hindi, Hinglish or English/);
  assert.match(instruction, /never roleplaying as a human/);
  assert.doesNotMatch(instruction, /Stark|J\.?A\.?R\.?V\.?I\.?S/i);

  const profile = sanitizeOperatorProfile({});
  const thanks = handlePersonaRequest({ prompt: "thanks", operator: profile });
  assert.equal(thanks.summary, "Always a pleasure, my lord.");
  const night = handlePersonaRequest({ prompt: "good night", operator: profile });
  assert.equal(night.summary, "Good night, my lord. I will be here when you need me.");
});

test("Persona answers real time and date questions from the zoned clock", () => {
  // 2026-12-20T14:32:00Z is Sunday 20 December, 8:02 PM in Asia/Kolkata.
  const now = new Date("2026-12-20T14:32:00Z");
  const time = handlePersonaRequest({ prompt: "what time is it", now });
  assert.match(time.summary, /8:02 PM/);
  assert.match(time.summary, /Sunday/);
  assert.match(time.summary, /Asia\/Kolkata/);

  const date = handlePersonaRequest({ prompt: "aaj ki date", now });
  assert.match(date.summary, /Sunday, 20 December 2026/);
  assert.doesNotMatch(time.summary, /AM/);

  const there = handlePersonaRequest({ prompt: "are you there", now });
  assert.equal(there.summary, "I am here, my lord. Listening.");

  const named = handlePersonaRequest({ prompt: "who am i", operator: sanitizeOperatorProfile({ name: "Saif" }) });
  assert.equal(named.summary, "You are Saif, my lord.");
  const unnamed = handlePersonaRequest({ prompt: "who am i", operator: sanitizeOperatorProfile({}) });
  assert.match(unnamed.summary, /default name/);
});

test("Ability catalog keeps approval-gated device actions truthful", () => {
  const catalog = ABILITY_CATALOG;
  assert.deepEqual(validateAbilityCatalog(), []);
  for (const id of ["system-screenshot", "camera-photo", "ui-automation", "whatsapp-ui", "notification-reply", "sms", "calls"]) {
    const ability = catalog.find((entry) => entry.id === id);
    assert.equal(ability.sensitive, true, id);
    assert.ok(ability.execution.includes("approval"), id);
    assert.ok(ability.requirementKeys.includes("approval"), id);
  }
  for (const id of ["notification-digest", "cloud-vault"]) {
    const ability = catalog.find((entry) => entry.id === id);
    assert.ok(ability.execution.includes("approval"), id);
    assert.ok(ability.requirementKeys.includes("approval"), id);
  }
});

test("Ability registry preserves compatibility IDs while describing routines and vault limits", () => {
  const routine = ABILITY_CATALOG.find((entry) => entry.id === "mission-decks");
  assert.equal(routine.name, "Local routine presets");
  assert.doesNotMatch(routine.name + routine.details + routine.examples.join(" "), /Mission Deck|mission deck/i);
  const vault = ABILITY_CATALOG.find((entry) => entry.id === "cloud-vault");
  assert.match(vault.details, /New Notion, Google Drive, and Gmail destination requests are blocked/);
  assert.match(vault.details, /No external delivery is claimed/);
  for (const id of ["gmail", "notion-connector", "drive-connector"]) {
    assert.equal(ABILITY_CATALOG.find((entry) => entry.id === id).status, "setup", id);
  }
});

test("Agent note saves block external destinations before writing and describe local receipts honestly", async () => {
  const agent = Object.create(AgentLoop.prototype);
  let writes = 0;
  agent.store = { createVaultEntry: async (entry) => { writes++; return entry; } };
  for (const destination of ["Notion", "Drive", "Google Drive", "Gmail"]) {
    const blocked = await agent._toolSaveNote({ destination, title: "Private", content: "secret" });
    assert.equal(blocked.success, false, destination);
    assert.match(blocked.result, /Nothing was saved or sent externally/);
  }
  assert.equal(writes, 0);
  const local = await agent._toolSaveNote({ destination: "Marcus", title: "Private", content: "secret" });
  assert.equal(local.success, true);
  assert.equal(writes, 1);
  assert.match(local.result, /Brain vault \(Marcus\)/);
  assert.match(local.result, /No external delivery was performed/);
});

test("Device operator profile persists without inventing capabilities", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  const deviceHeaders = { "x-jarvis-token": "test-device" };
  const registered = await invokeHandler(handler, {
    method: "POST",
    url: "/api/devices/register",
    headers: deviceHeaders,
    body: {
      deviceId: "pixel-real",
      name: "Pixel Test",
      capabilities: { accessibility: false },
      telemetry: { battery: 64 },
      operator: { name: "Ada", callSign: "alpha", title: "Operator", language: "en-IN" }
    }
  });
  assert.equal(registered.status, 200);
  assert.equal(registered.data.device.operator_profile.name, "Ada");
  assert.equal(registered.data.device.operator_profile.callSign, "ALPHA");
  assert.equal(registered.data.device.capabilities.accessibility, false);

  const heartbeat = await invokeHandler(handler, {
    method: "POST",
    url: "/api/devices/heartbeat",
    headers: deviceHeaders,
    body: { deviceId: "pixel-real", telemetry: { battery: 63 }, capabilities: { accessibility: false } }
  });
  assert.equal(heartbeat.status, 200);
  assert.equal(heartbeat.data.device.operator_profile.name, "Ada");

  const status = await invokeHandler(handler, {
    method: "POST",
    url: "/api/command",
    headers: deviceHeaders,
    body: { deviceId: "pixel-real", prompt: "status report" }
  });
  assert.equal(status.status, 200);
  assert.equal(status.data.kind, "persona");
  assert.match(status.data.summary, /Status report, my lord/);
  assert.match(status.data.summary, /battery 63%/);
  assert.equal(status.data.command, undefined);
});

test("Device model status shares per-route configuration without provider credentials", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  const names = ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "JARVIS_LLM_SMART_MODEL", "JARVIS_LLM_FAST_MODEL", "JARVIS_LLM_CONFIG"];
  const previous = Object.fromEntries(names.map((name) => [name, process.env[name]]));
  t.after(() => {
    for (const name of names) {
      if (previous[name] === undefined) delete process.env[name];
      else process.env[name] = previous[name];
    }
  });
  delete process.env.OPENAI_API_KEY;
  process.env.ANTHROPIC_API_KEY = "test-secret-that-must-not-leak";
  process.env.JARVIS_LLM_SMART_MODEL = "anthropic:claude-test";
  process.env.JARVIS_LLM_FAST_MODEL = "openai:gpt-test";
  process.env.JARVIS_LLM_CONFIG = JSON.stringify({
    models: { smart: { provider: "anthropic", model: "claude-test", apiKey: "nested-secret", baseUrl: "https://invalid.example" } }
  });
  const res = await invokeHandler(handler, {
    method: "GET",
    url: "/api/models/status",
    headers: { "x-jarvis-token": "test-device" }
  });
  assert.equal(res.status, 200);
  assert.equal(res.data.config.enabled, true);
  assert.deepEqual(res.data.config.models.smart, {
    provider: "anthropic", model: "claude-test", configured: true
  });
  assert.deepEqual(res.data.config.models.fast, {
    provider: "openai", model: "gpt-test", configured: false
  });
  assert.equal(res.data.config.providers, undefined);
  const serialized = JSON.stringify(res.data);
  assert.equal(serialized.includes("apiKey"), false);
  assert.equal(serialized.includes("test-secret-that-must-not-leak"), false);
  assert.equal(serialized.includes("nested-secret"), false);
  assert.equal(serialized.includes("baseUrl"), false);
});

test("Device polling withholds sensitive commands until explicit approval", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  const deviceHeaders = { "x-jarvis-token": "test-device" };
  const registered = await invokeHandler(handler, {
    method: "POST",
    url: "/api/devices/register",
    headers: deviceHeaders,
    body: { deviceId: "pixel-real", name: "Pixel Test", capabilities: {}, telemetry: {} }
  });
  assert.equal(registered.status, 200);

  await store.createCommand({
    id: "cmd-queued-unapproved",
    prompt: "Send an unapproved message",
    summary: "Unapproved",
    source: "user",
    device_id: "pixel-real",
    device_name: "Pixel Test",
    actions: [{ type: "send_message", recipient: "Mom", message: "hello", status: "queued" }],
    status: "queued"
  });
  const premature = await invokeHandler(handler, {
    method: "POST",
    url: "/api/devices/heartbeat",
    headers: deviceHeaders,
    body: { deviceId: "pixel-real", capabilities: {}, telemetry: {} }
  });
  assert.equal(premature.status, 200);
  assert.equal(premature.data.commands.length, 0);
  assert.equal((await store.getCommand("cmd-queued-unapproved")).status, "queued");

  await store.createCommand({
    id: "cmd-awaiting-approval",
    prompt: "Send an approved message",
    summary: "Approval test",
    source: "user",
    device_id: "pixel-real",
    device_name: "Pixel Test",
    actions: [{ type: "send_message", recipient: "Mom", message: "hello", status: "awaiting_approval" }],
    status: "awaiting_approval"
  });
  const crossDevice = await invokeHandler(handler, {
    method: "POST",
    url: "/api/commands/cmd-awaiting-approval/approve",
    headers: { "x-jarvis-token": "other-device" }
  });
  assert.equal(crossDevice.status, 403);
  assert.equal((await store.getCommand("cmd-awaiting-approval")).status, "awaiting_approval");

  const approved = await invokeHandler(handler, {
    method: "POST",
    url: "/api/commands/cmd-awaiting-approval/approve",
    headers: deviceHeaders
  });
  assert.equal(approved.status, 200);
  assert.equal(approved.data.command.status, "queued");
  assert.equal(approved.data.command.actions[0].approved, true);

  const polling = await invokeHandler(handler, {
    method: "POST",
    url: "/api/devices/heartbeat",
    headers: deviceHeaders,
    body: { deviceId: "pixel-real", capabilities: {}, telemetry: {} }
  });
  assert.deepEqual(polling.data.commands.map((command) => command.id), ["cmd-awaiting-approval"]);
  assert.equal(polling.data.commands[0].actions[0].approved, true);
});

test("Sensitive actions cannot bypass approval and queued work is not completion", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  for (const key of ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"]) delete process.env[key];
  await store.updateSettings({ confirm_sensitive_actions: false });

  const sensitive = await invokeHandler(handler, {
    method: "POST",
    url: "/api/agent",
    body: { prompt: "WhatsApp Mom saying hello", skipApproval: true }
  });
  assert.equal(sensitive.status, 200);
  assert.equal(sensitive.data.command.status, "awaiting_approval");
  assert.ok(sensitive.data.command.actions.some((action) => action.type === "send_message"));
  assert.ok(sensitive.data.command.actions.every((action) => action.status === "awaiting_approval"));

  const guard = new SafetyGuard(store, { requireApprovalForSensitive: false });
  const evaluation = guard.evaluate({
    prompt: "Send a message",
    actions: [{ type: "send_message" }]
  });
  assert.equal(evaluation.level, SAFETY_LEVELS.APPROVAL);
  assert.equal(evaluation.requiresApproval, true);

  const agent = new AgentLoop(store);
  const blocked = await agent._executeTool("send_message", {
    recipient: "Mom",
    message: "hello"
  }, { deviceId: "sim-pixel-9", source: "user", requireApproval: false });
  assert.equal(blocked.status, "approval_required");
  assert.equal(blocked.blocked, true);

  const queued = await agent._toolSetBrightness({ level: 55 }, "sim-pixel-9");
  assert.equal(queued.status, "queued");
  assert.equal(queued.success, false);
  assert.equal(queued.command.status, "queued");
  assert.match(queued.result, /Not executed or verified yet/);
  assert.doesNotMatch(queued.result, /Brightness set/);
});

test("AgentLoop continues after completed tools but stops at queued work", async t => {
  const store = fixture(t);
  const makeAgent = (toolResult) => {
    const agent = new AgentLoop(store);
    let modelCalls = 0;
    agent.router = {
      getAvailableProviders: () => ["mock"],
      chat: async () => {
        modelCalls += 1;
        return {
          content: modelCalls === 1
            ? "THOUGHT: run one step\nACTION: get_current_time\nPARAMS: {}"
            : "FINAL: Step finished",
          usage: { total_tokens: 1 }
        };
      }
    };
    agent.tools = { list: () => [] };
    agent.safety = {
      evaluate: () => ({ level: SAFETY_LEVELS.SAFE }),
      audit: async () => {}
    };
    agent.contextBuilder = { build: async () => ({ messages: [{ role: "system", content: "test" }] }) };
    agent.memory = { rememberConversation: async () => {} };
    agent._executeTool = async () => toolResult;
    return { agent, calls: () => modelCalls };
  };

  const completed = makeAgent({ success: true, status: "completed", result: "Step completed" });
  const completedResult = await completed.agent.execute({ goal: "Complete one step" });
  assert.equal(completedResult.success, true);
  assert.equal(completedResult.result, "Step finished");
  assert.equal(completed.calls(), 2);

  const queued = makeAgent({ success: false, status: "queued", result: "Queued, not executed" });
  const queuedResult = await queued.agent.execute({ goal: "Queue one step" });
  assert.equal(queuedResult.success, false);
  assert.equal(queuedResult.status, "queued");
  assert.equal(queued.calls(), 1);
});

test("Automation runs cannot disable sensitive-action approval", async t => {
  const store = fixture(t);
  await store.updateSettings({ confirm_sensitive_actions: false });
  await store.createRule({
    id: "rule-sensitive-test",
    name: "Sensitive test rule",
    prompt: "Test rule",
    event_type: "notification",
    condition: { app: "WhatsApp" },
    actions: [{
      type: "send_message",
      app: "WhatsApp",
      recipient: "Mom",
      message: "hello",
      label: "Send test message"
    }],
    enabled: true,
    cooldown_seconds: 0,
    target_device_id: "sim-pixel-9"
  });

  const fired = await evaluateRules(store, "notification", {
    id: "notification-test",
    app: "WhatsApp",
    sender: "Mom",
    text: "hello"
  }, "sim-pixel-9");
  assert.equal(fired.length, 1);
  const command = await store.getCommand(fired[0].commandId);
  assert.equal(command.status, "awaiting_approval");
  assert.ok(command.actions.every((action) => action.status === "awaiting_approval"));
});

test("Agent endpoint: deterministic command bina model ke chalta hai, novel prompt 503", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  for (const key of ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"]) delete process.env[key];

  // Known command → deterministic fallback, kaam rukta nahi.
  const known = await invokeHandler(handler, {
    method: "POST",
    url: "/api/agent",
    body: { prompt: "DND chalu karo" }
  });
  assert.equal(known.status, 200);
  assert.equal(known.data.ok, true);
  assert.equal(known.data.planSource, "deterministic");
  assert.equal(known.data.command.status, "completed");
  assert.equal((await store.listCommands()).length, 1);

  // Novel prompt + model band → deterministic fallback (notify intent) chalta hai,
  // kaam rukta nahi. Model wapas aaye to planHybrid usi intent ko model ko deta hai.
  const novel = await invokeHandler(handler, {
    method: "POST",
    url: "/api/agent",
    body: { prompt: "do something novel xyz" }
  });
  assert.equal(novel.status, 200);
  assert.equal(novel.data.planSource, "fallback");
  assert.equal(novel.data.command.actions[0].type, "notify");
  assert.equal((await store.listCommands()).length, 2);
});

test("Goals create deterministic milestones and proactive tick emits a nudge", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  for (const key of ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"]) delete process.env[key];

  const created = await invokeHandler(handler, { method: "POST", url: "/api/goals", body: { title: "UPSC prep", useModel: false } });
  assert.equal(created.status, 200);
  assert.ok(created.data.goal.milestones.length >= 2);

  const candidates = await candidateNudges(store, new Date());
  assert.equal(candidates.length, 1);
  assert.match(candidates[0].text, /UPSC prep/);

  const tick = await invokeHandler(handler, { method: "POST", url: "/api/proactive/tick" });
  assert.equal(tick.status, 200);
  assert.equal(tick.data.nudges, 1);
  const nudges = await store.listNudges();
  assert.equal(nudges.length, 1);
  assert.equal(nudges[0].status, "delivered");
});

test("Skills registry lists built-ins, registers and guards unsafe URLs", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  assert.ok(listSkillManifests().length >= 7);
  assert.equal(isSafePublicUrl("http://127.0.0.1/admin"), false);
  assert.equal(isSafePublicUrl("https://example.com/hook"), true);

  const list = await invokeHandler(handler, { url: "/api/skills" });
  assert.equal(list.status, 200);
  const reg = await invokeHandler(handler, { method: "POST", url: "/api/skills", body: { id: "my-hook", name: "My hook", kind: "webhook", url: "https://example.com" } });
  assert.equal(reg.status, 200);
  const run = await invokeHandler(handler, { method: "POST", url: "/api/skills/run", body: { skill: "http", arguments: { url: "http://localhost:3000/secret" } } });
  assert.equal(run.status, 200);
  assert.equal(run.data.ok, false);
});

test("Perception requires an image and a vision model", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  for (const key of ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"]) delete process.env[key];
  const noImage = await invokeHandler(handler, { method: "POST", url: "/api/perception/describe", body: { prompt: "x" } });
  assert.equal(noImage.status, 400);
  const noModel = await invokeHandler(handler, { method: "POST", url: "/api/perception/describe", body: { imageBase64: "AAAA" } });
  assert.equal(noModel.status, 503);
});

test("Briefing endpoint returns deterministic facts without a model", async t => {
  const store = fixture(t);
  const handler = createApiHandler(() => store);
  for (const key of ["ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY"]) delete process.env[key];
  const res = await invokeHandler(handler, { url: "/api/briefing?deviceId=sim-pixel-9" });
  assert.equal(res.status, 200);
  assert.match(res.data.text, /Battery:/);
  assert.equal(res.data.modelUsed, false);
});

test("Marcus X endpoints degrade gracefully when new Supabase tables are absent", async t => {
  const http = await import("node:http");
  const { SupabaseRestStore } = await import("../src/store.mjs");
  const tables = {
    jarvis_settings: [{ id: "default", confirm_sensitive_actions: true, timezone: "Asia/Kolkata", llm_config: { enabled: false } }],
    jarvis_devices: [],
    jarvis_commands: [],
    jarvis_scheduled_tasks: [],
    jarvis_event_rules: [],
    jarvis_notifications: [],
    jarvis_cloud_vault: [],
    jarvis_logs: []
  };
  const server = http.createServer(async (req, res) => {
    const u = new URL(req.url, "http://127.0.0.1");
    const table = u.pathname.replace(/^\/rest\/v1\//, "");
    res.setHeader("Content-Type", "application/json");
    if (!tables[table]) {
      res.statusCode = 404;
      return res.end(JSON.stringify({ message: "Table not found" }));
    }
    if (req.method === "GET") return res.end(JSON.stringify(tables[table]));
    const chunks = [];
    for await (const c of req) chunks.push(c);
    const body = chunks.length ? JSON.parse(Buffer.concat(chunks).toString("utf8")) : {};
    const row = { created_at: new Date().toISOString(), ...body };
    tables[table].push(row);
    res.end(JSON.stringify([row]));
  });
  await new Promise((r) => server.listen(0, "127.0.0.1", r));
  try {
    const store = new SupabaseRestStore(`http://127.0.0.1:${server.address().port}`, "mock-key");
    const handler = createApiHandler(() => store);
    const models = await invokeHandler(handler, { url: "/api/models" });
    assert.equal(models.status, 200);
    const memory = await invokeHandler(handler, { url: "/api/memory" });
    assert.equal(memory.status, 200);
    assert.deepEqual(memory.data.memories, []);
    const goals = await invokeHandler(handler, { url: "/api/goals" });
    assert.equal(goals.status, 200);
    const skills = await invokeHandler(handler, { url: "/api/skills" });
    assert.equal(skills.status, 200);
    assert.ok(skills.data.skills.length >= 7);
  } finally {
    server.close();
  }
});
