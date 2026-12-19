import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { evaluateMathExpression } from "../src/skills/math-expression.mjs";
import { solveMath } from "../src/skills/utility-skills.mjs";

test("numeric parser evaluates arithmetic, parentheses, percent and exponent precedence", () => {
  assert.equal(evaluateMathExpression("(12 + 8) * 3"), 60);
  assert.equal(evaluateMathExpression("50% + 2"), 2.5);
  assert.equal(evaluateMathExpression("2^3^2"), 512);
  assert.equal(evaluateMathExpression("2**3"), 8);
  assert.equal(evaluateMathExpression("-2^2"), -4);
  assert.equal(evaluateMathExpression("2^-2"), 0.25);
  assert.equal(evaluateMathExpression("1--2"), 3);
  assert.equal(solveMath({ expression: "(12 + 8) * 3" }).result, 60);
});

test("numeric parser rejects code, identifiers, malformed input and non-finite results", () => {
  for (const expression of [
    "process.exit(1)",
    "globalThis.process",
    "constructor.constructor('return process')()",
    "2;process.exit(1)",
    "2(3)",
    "1/0",
    "2+",
    "(2+3",
    "1.2.3"
  ]) {
    assert.throws(() => evaluateMathExpression(expression), undefined, expression);
    assert.match(String(solveMath({ expression }).error), /Math error/);
  }
});

test("numeric parser bounds input size and nesting", () => {
  assert.throws(() => evaluateMathExpression("1".repeat(257)), /too long/);
  assert.throws(() => evaluateMathExpression("(".repeat(70) + "1" + ")".repeat(70)), /deeply nested/);
  assert.throws(() => evaluateMathExpression("-".repeat(70) + "1"), /deeply nested/);
});

test("utility skills contain no host dynamic evaluator", () => {
  const source = readFileSync(new URL("../src/skills/utility-skills.mjs", import.meta.url), "utf8");
  assert.doesNotMatch(source, /\bFunction\s*\(/);
  assert.doesNotMatch(source, /\beval\s*\(/);
});
