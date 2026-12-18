import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { LocalJsonStore } from "../src/store.mjs";
import { remember, recall, forget, buildContext, memorySummary } from "../src/memory/index.mjs";
import { extractFactsDeterministic } from "../src/memory/extract.mjs";

function fixture(t) {
  const dir = mkdtempSync(path.join(tmpdir(), "jarvis-memory-"));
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
