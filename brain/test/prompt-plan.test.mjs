import test from "node:test";
import assert from "node:assert/strict";
import { planPrompt } from "../src/chat/prompt-plan.mjs";

test("small talk gets a one-line persona and no history", () => {
  for (const text of ["thanks", "theek hai bhai", "acha thik"]) {
    const plan = planPrompt({ text, allowPhoneAction: false });
    assert.equal(plan.persona, "micro", text);
    assert.equal(plan.historyTurns, 0, text);
    assert.equal(plan.operatorLine, false, text);
    assert.equal(plan.memory, null, text);
  }
});

test("a fresh question carries two turns and no memories", () => {
  const plan = planPrompt({ text: "AutoCAD ke baare me batao" });
  assert.equal(plan.persona, "full");
  assert.equal(plan.historyTurns, 2);
  assert.equal(plan.memory, null);
  assert.equal(plan.reason, "standalone question");
});

test("a follow-up keeps the recent conversation", () => {
  for (const text of ["iska matlab kya hai", "aur batao", "uska layer lock"]) {
    const plan = planPrompt({ text });
    assert.equal(plan.historyTurns, 6, text);
    assert.equal(plan.reason, "follow-up", text);
  }
});

test("memories ride only on messages about the user", () => {
  const personal = planPrompt({ text: "mujhe kya pasand hai, yaad hai?" });
  assert.deepEqual(personal.memory, { limit: 3, maxChars: 400 });
  const general = planPrompt({ text: "bitcoin kya hota hai aur kaise kaam karta hai" });
  assert.equal(general.memory, null);
});

test("the phone tool is offered only when the caller allows it", () => {
  assert.equal(planPrompt({ text: "torch on karo", allowPhoneAction: true }).tools, true);
  assert.equal(planPrompt({ text: "torch on karo", allowPhoneAction: false }).tools, false);
});

test("a short command is never downgraded to small talk", () => {
  const plan = planPrompt({ text: "torch on karo", allowPhoneAction: true });
  assert.equal(plan.persona, "full");
  assert.equal(plan.reason, "follow-up");
});
