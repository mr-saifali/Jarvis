const MAX_EXPRESSION_CHARS = 256;
const MAX_DEPTH = 64;
const MAX_OPERATIONS = 1_024;

/** Small numeric parser: no identifiers, calls, eval, Function, or host access. */
export function evaluateMathExpression(input) {
  const source = String(input ?? "");
  if (!source.trim()) throw new Error("Invalid expression");
  if (source.length > MAX_EXPRESSION_CHARS) throw new Error("Expression is too long");

  let index = 0;
  let operations = 0;

  function fail(message = "Invalid expression") {
    throw new Error(message);
  }

  function skipSpace() {
    while (/\s/.test(source[index] || "")) index += 1;
  }

  function consume(operator) {
    skipSpace();
    if (source[index] !== operator) return false;
    index += 1;
    operations += 1;
    if (operations > MAX_OPERATIONS) fail("Expression is too complex");
    return true;
  }

  function primary(depth) {
    if (depth > MAX_DEPTH) fail("Expression is too deeply nested");
    skipSpace();
    if (consume("(")) {
      const value = additive(depth + 1);
      if (!consume(")")) fail("Missing closing parenthesis");
      return value;
    }
    skipSpace();
    const match = source.slice(index).match(/^(?:\d+(?:\.\d*)?|\.\d+)/);
    if (!match) fail("Expected a number or parenthesized expression");
    index += match[0].length;
    const value = Number(match[0]);
    if (!Number.isFinite(value)) fail("Number is not finite");
    return value;
  }

  function unary(depth) {
    if (depth > MAX_DEPTH) fail("Expression is too deeply nested");
    if (consume("+")) return unary(depth + 1);
    if (consume("-")) return -unary(depth + 1);
    return power(depth);
  }

  function power(depth) {
    if (depth > MAX_DEPTH) fail("Expression is too deeply nested");
    const base = primary(depth);
    skipSpace();
    const doubleStar = source.slice(index, index + 2) === "**";
    if (doubleStar) {
      index += 2;
      operations += 1;
      if (operations > MAX_OPERATIONS) fail("Expression is too complex");
    }
    if (doubleStar || consume("^")) {
      // Parse unary on the right for right associativity and negative exponents.
      return Math.pow(base, unary(depth + 1));
    }
    skipSpace();
    if (consume("%")) return base / 100;
    return base;
  }

  function multiplicative(depth) {
    let value = unary(depth);
    while (true) {
      if (consume("*")) value *= unary(depth);
      else if (consume("/")) value /= unary(depth);
      else return value;
    }
  }

  function additive(depth) {
    let value = multiplicative(depth);
    while (true) {
      if (consume("+")) value += multiplicative(depth);
      else if (consume("-")) value -= multiplicative(depth);
      else return value;
    }
  }

  const result = additive(0);
  skipSpace();
  if (index !== source.length) fail("Unexpected character or operator");
  if (typeof result !== "number" || !Number.isFinite(result)) fail("Result is not a finite number");
  return result;
}
