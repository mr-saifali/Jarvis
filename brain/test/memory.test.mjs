import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { remember, recall, forget, buildContext, memorySummary, MemoryEngine, MEMORY_TYPES } from "../src/memory/index.mjs";
import { extractFactsDeterministic } from "../src/memory/extract.mjs";
import { executeNaturalSkill } from "../src/skills/natural-command.mjs";
import { ContextBuilder } from "../src/context/context-builder.mjs";
import { chat } from "../src/chat/session.mjs";
import { enableRemoteRequestsForTests } from "./remote-test-helper.mjs";

const restoreRemoteRequests = enableRemoteRequestsForTests();
test.after(restoreRemoteRequests);

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "marcus-memory-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  return new LocalJsonStore(path.join(dir, "state.json"));
}

test("Deterministic extraction pulls facts from Hinglish memory commands", () => {
  const facts = extractFactsDeterministic("yaad rakho: meri meeting kal 3 baje hai");
  assert.equal(facts.length, 1);
  assert.match(facts[0].text, /meri meeting kal 3 baje hai/i);
  assert.equal(extractFactsDeterministic("hello").length, 0);
});

test("remember stores, dedupes and recalls facts", async t => {
  const store = fixture(t);
  const first = await remember(store, { text: "yaad rakho: meri meeting kal 3 baje hai" });
  assert.equal(first.skipped, false);
  assert.equal(first.remembered.length, 1);
  const dup = await remember(store, { text: "yaad rakho: meri meeting kal 3 baje hai" });
  assert.equal(dup.remembered.length, 1);
  assert.equal((await store.listMemories()).length, 1);

  const hits = await recall(store, "meeting kal");
  assert.equal(hits.length, 1);
  assert.match(hits[0].text, /meeting/i);
});

test("forget removes by id, by query, or everything", async t => {
  const store = fixture(t);
  const a = await remember(store, { text: "yaad rakho: mujhe chai pasand hai" });
  await remember(store, { text: "yaad rakho: meri bike ka number 1234 hai" });
  assert.equal((await store.listMemories()).length, 2);

  let out = await forget(store, { query: "bike" });
  assert.equal(out.deleted, 1);
  assert.equal((await store.listMemories()).length, 1);

  out = await forget(store, { id: a.remembered[0].id });
  assert.equal(out.deleted, 1);
  assert.equal((await store.listMemories()).length, 0);

  await remember(store, { text: "yaad rakho: kuch bhi" });
  out = await forget(store, { all: true });
  assert.equal(out.deleted, 1);
});

test("buildContext produces a bounded memory block", async t => {
  const store = fixture(t);
  await remember(store, { text: "yaad rakho: meri meeting kal 3 baje hai" });
  const ctx = await buildContext(store, "meeting");
  assert.match(ctx, /Tumhari memory/);
  assert.match(ctx, /meeting/i);
  assert.equal(await buildContext(store, "nonexistentxyz"), "");
});

test("memorySummary counts kinds and profiles", async t => {
  const store = fixture(t);
  await remember(store, { text: "yaad rakho: mujhe chai pasand hai" });
  await store.upsertProfile({ id: "p1", subject: "user", predicate: "name", object: "Saif" });
  const summary = await memorySummary(store);
  assert.equal(summary.total, 1);
  assert.equal(summary.profiles, 1);
});

test("explicit memory is saved as written while automatic extraction can skip chatter", async t => {
  const store = fixture(t);
  const text = "I work from Patna and prefer Hinglish for weekly planning.";
  const saved = await remember(store, {
    text,
    deviceId: "android-a",
    explicit: true,
    allowModel: false
  });
  assert.equal(saved.remembered.length, 1);
  assert.equal(saved.remembered[0].text, text);
  assert.equal(saved.remembered[0].device_id, "android-a");

  const automatic = await remember(store, {
    text: "hello, how are you?",
    deviceId: "android-a",
    allowModel: false
  });
  assert.equal(automatic.skipped, true);
  assert.equal((await store.listMemories(50, "android-a")).length, 1);
});

test("ordinary chat does not save memories; an explicit request saves exact device-scoped text", async t => {
  const store = fixture(t);
  const envNames = [
    "ANTHROPIC_API_KEY", "OPENAI_API_KEY", "GEMINI_API_KEY", "GOOGLE_API_KEY",
    "META_API_KEY", "JARVIS_LLM_CONFIG"
  ];
  const previous = Object.fromEntries(envNames.map((name) => [name, process.env[name]]));
  for (const name of envNames) delete process.env[name];
  t.after(() => {
    for (const name of envNames) {
      if (previous[name] === undefined) delete process.env[name];
      else process.env[name] = previous[name];
    }
  });

  const ordinary = await chat(store, {
    message: "My name is Saif and my favorite tea is masala chai",
    device: { id: "android-a" }
  });
  assert.equal(ordinary.modelUsed, false);
  assert.equal((await store.listMemories(50, "android-a")).length, 0);

  await chat(store, {
    message: "Remember: my favorite tea is masala chai",
    device: { id: "android-a" }
  });
  const memories = await store.listMemories(50, "android-a");
  assert.equal(memories.length, 1);
  assert.equal(memories[0].text, "my favorite tea is masala chai");
  assert.equal(memories[0].source, "user");
  assert.equal(memories[0].device_id, "android-a");
  assert.equal((await store.listMemories(50, "android-b")).length, 0);
});

test("device memory recall, context and deletion cannot cross phone boundaries", async t => {
  const store = fixture(t);
  const own = await remember(store, {
    text: "Remember: my favorite tea is masala chai",
    deviceId: "android-a",
    explicit: true,
    allowModel: false
  });
  await remember(store, {
    text: "Remember: my favorite tea is green tea",
    deviceId: "android-b",
    explicit: true,
    allowModel: false
  });
  await store.upsertProfile({ id: "p1", subject: "user", predicate: "name", object: "Private" });

  const ownRecall = await recall(store, "tea", { deviceId: "android-a" });
  assert.equal(ownRecall.length, 1);
  assert.match(ownRecall[0].text, /masala chai/i);
  const context = await buildContext(store, "tea", { deviceId: "android-a" });
  assert.match(context, /masala chai/i);
  assert.doesNotMatch(context, /green tea|Private/);

  const wrongDelete = await forget(store, {
    id: own.remembered[0].id,
    deviceId: "android-b"
  });
  assert.equal(wrongDelete.deleted, 0);
  assert.equal((await store.listMemories(50, "android-a")).length, 1);
});

test("natural chat memory saves explicit facts and recalls only the requesting phone", async t => {
  const store = fixture(t);
  const saved = await executeNaturalSkill(store,
    "Remember: I work from Patna and prefer masala chai",
    { source: "device", deviceId: "android-a" }
  );
  assert.equal(saved.ok, true);
  assert.match(saved.summary, /Patna/);
  await executeNaturalSkill(store,
    "Remember: I work from Delhi and prefer green tea",
    { source: "device", deviceId: "android-b" }
  );

  const own = await executeNaturalSkill(store,
    "what do you remember about work",
    { source: "device", deviceId: "android-a" }
  );
  assert.match(own.summary, /Patna/);
  assert.doesNotMatch(own.summary, /Delhi|green tea/);
  assert.equal((await store.listMemories(50, "android-a")).length, 1);
  assert.equal((await store.listMemories(50, "android-b")).length, 1);
});

test("full chat context keeps device state, history and extracted facts in scope", async t => {
  const store = fixture(t);
  await store.upsertDevice({
    id: "android-a", name: "Phone A", model: "A", online: true,
    telemetry: { battery: 11 }
  });
  await store.upsertDevice({
    id: "android-b", name: "Phone B secret", model: "B", online: true,
    telemetry: { battery: 99 }
  });
  await store.createCommand({
    id: "cmd-a", device_id: "android-a", source: "device",
    prompt: "A private prompt", status: "queued"
  });
  await store.createCommand({
    id: "cmd-b", device_id: "android-b", source: "device",
    prompt: "B private prompt", status: "completed"
  });
  const engine = new MemoryEngine(store);
  await engine.remember({ content: "Patna fact", deviceId: "android-a", importance: 8 });
  await engine.remember({ content: "Delhi private fact", deviceId: "android-b", importance: 8 });
  await engine.extractAndRemember("I live in Patna", { deviceId: "android-a" });

  const builder = new ContextBuilder(store, engine);
  const own = await builder.build({
    userMessage: "hello",
    deviceId: "android-a",
    source: "device",
    includeTimeProfile: false
  });
  const ownText = JSON.stringify(own.messages);
  assert.match(ownText, /Phone A/);
  assert.match(ownText, /Patna fact/);
  assert.match(ownText, /A private prompt/);
  assert.doesNotMatch(ownText, /Phone B secret|Delhi private fact|B private prompt/);

  const missing = await builder.build({
    userMessage: "hello",
    deviceId: "android-missing",
    source: "device",
    includeTimeProfile: false
  });
  assert.match(JSON.stringify(missing.messages), /No device connected/);
  assert.doesNotMatch(JSON.stringify(missing.messages), /Phone A|Phone B secret/);

  const ownFacts = await engine.recall("Patna", { deviceId: "android-a" });
  const otherFacts = await engine.recall("Patna", { deviceId: "android-b" });
  assert.equal(ownFacts.length > 0, true);
  assert.equal(otherFacts.some((memory) => String(memory.content).includes("Patna")), false);
  assert.equal(otherFacts.every((memory) => memory.device_id === "android-b"), true);
});

test("MemoryEngine supabase table missing ho to local fallback — 500 nahi", async t => {
  const store = fixture(t);
  // Supabase-mode store jisme `jarvis_memory` table nahi hai.
  store.mode = "supabase";
  store._rest = async () => { throw new Error("relation jarvis_memory does not exist"); };
  store.addLog = async () => {};

  const engine = new MemoryEngine(store);
  const stored = await engine.remember({
    type: MEMORY_TYPES.FACT,
    content: "User ka naam Saif hai",
    importance: 8
  });
  assert.equal(stored.content, "User ka naam Saif hai");

  const hits = await engine.recall("Saif");
  assert.equal(hits.length, 1);
  assert.equal(hits[0].content, "User ka naam Saif hai");

  const stats = await engine.stats();
  assert.equal(stats.total, 1);
  assert.equal(stats.byType.fact, 1);

  await engine.forget(stored.id);
  assert.equal((await engine.recall("Saif")).length, 0);
});
