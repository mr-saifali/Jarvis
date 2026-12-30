import test from "node:test";
import assert from "node:assert/strict";
import { parseCapture, addCapture, completeCapture, founderBoard, founderBrief } from "../src/founder/board.mjs";
import { SERVER_TOOLS, PHONE_TOOLS, ALL_TOOLS, runServerTool } from "../src/harness/tools.mjs";
import { LocalJsonStore } from "../src/store.mjs";

function tempStore() {
  return new LocalJsonStore(`/tmp/founder-${Date.now()}-${Math.random().toString(36).slice(2)}.json`);
}

test("quick capture parses types, due hints, person and tags", () => {
  const f = parseCapture("followup: Ravi ko quote bhejna kal shaam 6 #startup");
  assert.equal(f.type, "followup");
  assert.equal(f.person, "Ravi");
  assert.deepEqual(f.tags, ["startup"]);
  assert.ok(f.dueAt);
  const in30 = parseCapture("todo: deploy fix in 30 min", new Date("2026-12-30T10:00:00.000Z"));
  assert.equal(in30.type, "todo");
  assert.equal(in30.dueAt, "2026-12-30T10:30:00.000Z");
  assert.equal(parseCapture("bug: checkout 500").type, "bug");
  assert.equal(parseCapture("idea: voice onboarding #ai").type, "idea");
  assert.equal(parseCapture("just a random thought").type, "note");
});

test("founder board ranks overdue, due today and top 3, and brief is deterministic", async () => {
  const store = tempStore();
  const now = new Date("2026-12-30T10:00:00.000Z"); // 15:30 IST
  const past = new Date("2026-12-29T10:00:00.000Z").toISOString();
  const laterToday = new Date("2026-12-30T13:00:00.000Z").toISOString(); // 18:30 IST
  await addCapture(store, { text: "followup: Ravi ko quote bhejna", deviceId: "p1", now });
  await store.updateCapture((await store.listCaptures(10))[0].id, { due_at: past });
  await addCapture(store, { text: "todo: invoice final karo", deviceId: "p1", now });
  await store.updateCapture((await store.listCaptures(10))[0].id, { due_at: laterToday });
  await addCapture(store, { text: "idea: #ai onboarding", deviceId: "p1", now });
  await addCapture(store, { text: "bug: checkout pe 500", deviceId: "p1", now });

  const board = await founderBoard(store, { deviceId: "p1", now });
  assert.equal(board.overdue.length, 1);
  assert.equal(board.dueToday.length, 1);
  assert.equal(board.backlog.length, 2);
  assert.equal(board.top3.length, 3);
  assert.equal(board.top3[0].type, "followup");

  const brief = await founderBrief(store, { deviceId: "p1", now });
  assert.match(brief.text, /OVERDUE/);
  assert.match(brief.text, /Top 3 next actions/);
  assert.match(brief.text, /Ravi ko quote/);

  const done = await completeCapture(store, { text: "Ravi ko quote", deviceId: "p1" });
  assert.equal(done.status, "done");
  assert.equal((await founderBoard(store, { deviceId: "p1", now })).overdue.length, 0);
  assert.equal((await founderBrief(store, { deviceId: "p1", mode: "wrap", now })).counts.doneToday, 1);
});

test("founder tools are wired into the Harness catalogue", async () => {
  const serverNames = SERVER_TOOLS.map((t) => t.name);
  for (const n of ["founder_capture", "founder_board", "founder_done"]) assert.ok(serverNames.includes(n));
  const phoneNames = PHONE_TOOLS.map((t) => t.name);
  for (const n of ["browser_inspect", "code_search", "dev_sandbox"]) assert.ok(phoneNames.includes(n));
  assert.equal(SERVER_TOOLS.length, 18);
  assert.equal(PHONE_TOOLS.length, 47);
  assert.equal(ALL_TOOLS.length, 65);

  const store = tempStore();
  const saved = await runServerTool("founder_capture", { text: "followup: Client ko proposals bhejna kal" }, { store, deviceId: "p1" });
  assert.match(saved, /Saved \[followup\]/);
  const board = await runServerTool("founder_board", {}, { store, deviceId: "p1" });
  assert.match(board, /Client ko proposals/);
  const done = await runServerTool("founder_done", { text: "proposals" }, { store, deviceId: "p1" });
  assert.match(done, /Marked done/);
});
