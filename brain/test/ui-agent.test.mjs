import test from "node:test";
import assert from "node:assert/strict";
import { normalizeStep, looksSensitive } from "../src/agent/ui-agent.mjs";

test("normalizeStep marks pay/send taps sensitive even if model forgot", () => {
  const snap = "[1] Button \"Search\"\n[4] Button \"Pay ₹499\" clickable";
  const step = normalizeStep({ action: "tap", index: 4, text: "", say: "Paying", sensitive: false }, snap);
  assert.equal(step.sensitive, true);
  const safe = normalizeStep({ action: "tap", index: 1, text: "", say: "Search", sensitive: false }, snap);
  assert.equal(safe.sensitive, false);
});

test("normalizeStep falls back to done for unknown actions and fixes urls", () => {
  assert.equal(normalizeStep({ action: "hack" }).action, "done");
  assert.equal(normalizeStep({ action: "open_url", text: "irctc.co.in", index: -1 }).text, "https://irctc.co.in");
});

test("typing is never sensitive by itself", () => {
  assert.equal(looksSensitive({ action: "type", target: "Send" }), false);
});
