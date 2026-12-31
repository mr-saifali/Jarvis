import test from "node:test";
import assert from "node:assert/strict";
import { LocalJsonStore } from "../src/store.mjs";
import { verifyReply } from "../src/harness/verify.mjs";
import {
  balanceGuard, recordModelUsage, recordRunOutcome, roiSummary,
  promoteWinRoutine, matchWinRoutine, replayWinRoutine, normalizeOutcome
} from "../src/harness/roi.mjs";
import { runHarness } from "../src/harness/index.mjs";
import { createApiHandler } from "../api/index.mjs";
import { createCloudDeck, DEFAULT_CARDS } from "../src/cloud/deck.mjs";

const env = () => ({
  ARENA_API_KEY: "test-key",
  ARENA_MODEL: "arena-auto",
  ARENA_AUTO_BUDGET_USD: "48",
  ARENA_DIRECT_BUDGET_USD: "15",
  ARENA_LOW_BALANCE_USD: "5",
  JARVIS_REMOTE_LLM_ENABLED: "true",
  JARVIS_REMOTE_HARD_CAPS: "true",
  JARVIS_REMOTE_USD_LIMIT_REQUEST: "0.50",
  JARVIS_REMOTE_USD_LIMIT_DAY: "0.50",
  JARVIS_REMOTE_USD_LIMIT_MONTH: "10",
  JARVIS_REMOTE_TOKEN_LIMIT_DAY: "250000",
  JARVIS_REMOTE_TOKEN_LIMIT_MONTH: "2000000",
  JARVIS_SPENDING_LEDGER_PATH: `/tmp/tier1-ledger-${Date.now()}-${Math.random().toString(36).slice(2)}.json`
});

function tmp() {
  return new LocalJsonStore(`/tmp/tier1-store-${Date.now()}-${Math.random().toString(36).slice(2)}.json`);
}

function transcript(calls, outputs) {
  return [
    { role: "assistant", calls: calls.map((name, i) => ({ id: `t${i}`, name, args: {} })) },
    { role: "tool", results: calls.map((name, i) => ({ id: `t${i}`, name, output: outputs[i] || "Done" })) }
  ];
}

test("Tier 1: evidence-gated money claims need successful tool acknowledgement", () => {
  const noTools = verifyReply({ reply: "Invoice ban gaya aur email bhej di.", transcript: [] });
  assert.equal(noTools.ok, false);
  assert.ok(noTools.issues.includes("unverified_invoice"));
  assert.ok(noTools.issues.includes("unverified_sent"));
  assert.match(noTools.reply, /verify nahi ho paayi/);

  const pending = verifyReply({
    reply: "Invoice ban gaya, payment link mil gaya aur meeting book ho gayi.",
    transcript: transcript(
      ["create_invoice", "create_payment_link", "book_meeting"],
      ["Sent to Android; waiting_user", "Approval required", "Sent request to Android; delivery not confirmed."]
    )
  });
  assert.equal(pending.ok, false);
  assert.ok(pending.issues.includes("unverified_invoice"));
  assert.ok(pending.issues.includes("unverified_payment"));
  assert.ok(pending.issues.includes("unverified_booking"));

  const confirmed = verifyReply({
    reply: "Invoice ban gaya, payment link mil gaya aur order book ho gaya.",
    transcript: transcript(
      ["create_invoice", "create_payment_link", "browser_submit"],
      ["Invoice INV-42 created", "Payment link live: pay.example/42", "Order confirmed #42"]
    )
  });
  assert.equal(confirmed.ok, true);
  assert.deepEqual(confirmed.issues, []);
});

test("Tier 1: ROI ledger records goal, tokens/$, tools, verified result and outcome", async () => {
  const store = tmp();
  const tr = transcript(["web_search", "browser_workflow"], ["ok", "workflow complete"]);
  const verification = verifyReply({ reply: "Lead save ho gaya.", transcript: tr });
  assert.equal(verification.ok, true);
  const { row, routine } = await recordRunOutcome(store, {
    deviceId: "pixel", goal: "Lead save karo", model: "arena/arena-auto",
    usage: { input: 3000, output: 1024 }, verification, transcript: tr,
    outcome: "lead", leads: 2, earnedUsd: 12.5
  });
  assert.equal(row.goal, "Lead save karo");
  assert.equal(row.outcome, "lead");
  assert.equal(row.verified, true);
  assert.equal(row.leads, 2);
  assert.equal(row.earnedUsd, 12.5);
  assert.ok(row.tokens > 4000);
  assert.ok(row.usd > 0);
  assert.deepEqual(row.tools, ["web_search", "browser_workflow"]);
  // No unsafe auto-promotion for a lead-capture claim (browser_workflow may submit forms)
  const safe = promoteWinRoutine([], {
    goal: "Weather check karo aur batao",
    transcript: transcript(["weather", "remember"], ["28C", "Saved"]),
    verification: { ok: true, issues: [] },
    outcome: "saved", usd: 0.004
  });
  assert.ok(safe);
  assert.equal(safe[0].steps.length, 2);
  assert.equal(normalizeOutcome("$25"), "earned");

  const summary = await roiSummary(store, { env: env() });
  assert.equal(summary.today.tasks, 1);
  assert.equal(summary.today.leads, 2);
  assert.equal(summary.today.earnedUsd, 12.5);
  assert.ok(summary.today.spendUsd > 0);
});

test("Tier 1: Win → 0-token deterministic routine replay", async () => {
  const tr = transcript(["weather", "remember"], ["28C", "Saved"]);
  const win = promoteWinRoutine([], {
    goal: "Aaj ka weather check karo aur yaad rakh lo",
    transcript: tr, verification: { ok: true, issues: [] }, outcome: "saved", usd: 0.004
  });
  assert.equal(win.length, 1);
  assert.match(matchWinRoutine(win, "weather check karo aur yaad rakh lo").name, /weather/);
  const replay = replayWinRoutine(win, "Aaj weather check karo yaad rakh lo");
  assert.equal(replay.replayed, true);
  assert.equal(replay.brainTokens, 0);
  assert.equal(replay.tokensUsed, 0);
  assert.deepEqual(replay.actions.map((a) => a.tool), ["weather", "remember"]);
  // Dangerous tools can never enter a replay routine
  const unsafe = promoteWinRoutine([], {
    goal: "Order book karo aur payment bhejo",
    transcript: transcript(["browser_submit", "create_payment_link"], ["ok", "ok"]),
    verification: { ok: true, issues: [] }, outcome: "earned", usd: 0.01
  });
  assert.equal(unsafe, null);
});

test("Tier 1: real Arena accounting guard alerts low balance and hard-stops exhausted", async () => {
  const store = tmp();
  const cfg = env();
  await recordModelUsage(store, { provider: "arena", model: "arena-auto", usage: { input: 150_000_000, output: 0 }, env: cfg });
  const low = balanceGuard(cfg, (await store.getSettings()).arenaUsage);
  assert.equal(low.low, true);
  assert.equal(low.ok, true);
  assert.match(low.warning, /Billing/);

  await recordModelUsage(store, { provider: "arena", model: "arena-auto", usage: { input: 20_000_000, output: 0 }, env: cfg });
  const stopped = balanceGuard(cfg, (await store.getSettings()).arenaUsage);
  assert.equal(stopped.exhausted, true);
  assert.equal(stopped.ok, false);

  // Harness refuses paid calls once estimated Arena balance is exhausted.
  const res = await runHarness({ goal: "Kuch bhi karo", transcript: [], state: {}, store, env: cfg });
  assert.equal(res.status, "done");
  assert.ok(res.verification.issues.includes("arena_balance_exhausted"));
  assert.match(res.reply, /Billing/);
});

test("Tier 1: API ROI/digest/usage/routines endpoints + Cloud Deck ROI card", async () => {
  const store = tmp();
  const cfg = env();
  const token = "a".repeat(64);
  const previous = process.env.JARVIS_DEVICE_TOKENS;
  process.env.JARVIS_DEVICE_TOKENS = JSON.stringify({ "android-roi": token });
  const handler = createApiHandler(() => store, { githubEnv: cfg });
  const call = async (path, method = "GET", body = null) => {
    const req = { method, url: path, headers: { "x-jarvis-token": token },
      on() {}, async *[Symbol.asyncIterator]() { if (body) yield Buffer.from(JSON.stringify(body)); } };
    const chunks = [];
    let status = 0;
    const res = {
      statusCode: 0,
      end(text) { chunks.push(text || ""); },
      setHeader() {}, getHeader() {}
    };
    await handler(req, res);
    return { status: res.statusCode, body: JSON.parse(chunks.join("")) };
  };

  const digest = await call("/api/roi/digest");
  assert.equal(digest.status, 200);
  assert.match(digest.body.card, /Aaj kharch/);
  const usage = await call("/api/arena/usage");
  assert.equal(usage.status, 200);
  assert.equal(usage.body.guard.ok, true);
  assert.match(usage.body.digest, /Arena aaj/);
  const routines = await call("/api/routines");
  assert.equal(routines.status, 200);
  assert.equal(routines.body.routines.length, 0);
  const replay = await call("/api/routines/replay", "POST", { goal: "weather check karo" });
  assert.equal(replay.status, 200);
  assert.equal(replay.body.replayed, false);
  assert.equal(replay.body.tokensUsed, 0);

  const deck = createCloudDeck({ env: cfg, store, githubAgent: {} });
  assert.ok(DEFAULT_CARDS.some((c) => c.id === "roi"));
  const data = await deck.data("roi");
  assert.equal(data.ok, true);
  assert.match(data.payload.card, /kaam done/);
  const { dailyBriefing2 } = await import("../src/proactive/briefing2.mjs");
  const brief = await dailyBriefing2(store, {}, {}, { useModel: false });
  assert.match(brief.text, /Aaj ka hisaab/);
  assert.match(brief.text, /Arena estimated baaki/);
  if (previous === undefined) delete process.env.JARVIS_DEVICE_TOKENS;
  else process.env.JARVIS_DEVICE_TOKENS = previous;
});
