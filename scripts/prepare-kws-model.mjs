// Normalises a sherpa-onnx KWS model for Marcus and generates the keyword list.
//
// Input : a directory tree holding encoder/decoder/joiner .onnx + tokens.txt
// Output: <outDir>/encoder.onnx, decoder.onnx, joiner.onnx, tokens.txt,
//         keywords.txt (one keyword per line) and keywords-inline.txt (slash separated)
//
// The model ships with its own keyword list; we replace it with the names the
// user actually says, converted to the model's BPE tokens so the spotter can
// match them.
import fs from "node:fs";
import path from "node:path";

const [, , srcRoot, outDir] = process.argv;
if (!srcRoot || !outDir) {
  console.error("usage: prepare-kws-model.mjs <model-src> <assets-out>");
  process.exit(2);
}

function walk(dir, acc = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) walk(full, acc);
    else acc.push(full);
  }
  return acc;
}

const files = walk(srcRoot);
// Prefer an int8 variant when the model ships one: same accuracy for a wake
// word, but a fraction of the size inside the APK.
const pick = (re) => {
  const matches = files.filter((f) => re.test(path.basename(f)));
  return matches.find((f) => /int8/i.test(path.basename(f))) ?? matches[0];
};
const encoder = pick(/^encoder.*\.onnx$/i);
const decoder = pick(/^decoder.*\.onnx$/i);
const joiner = pick(/^joiner.*\.onnx$/i);
const tokensFile = pick(/^tokens\.txt$/i);

const required = [
  ["encoder", encoder],
  ["decoder", decoder],
  ["joiner", joiner],
  ["tokens.txt", tokensFile],
];
for (const [label, value] of required) {
  if (!value) {
    console.error(`missing ${label} under ${srcRoot}`);
    process.exit(1);
  }
}

fs.mkdirSync(outDir, { recursive: true });
fs.copyFileSync(encoder, path.join(outDir, "encoder.onnx"));
fs.copyFileSync(decoder, path.join(outDir, "decoder.onnx"));
fs.copyFileSync(joiner, path.join(outDir, "joiner.onnx"));
fs.copyFileSync(tokensFile, path.join(outDir, "tokens.txt"));

const tokens = new Set();
for (const line of fs.readFileSync(tokensFile, "utf8").split("\n")) {
  const token = line.trim().split(/\s+/)[0];
  if (token) tokens.add(token);
}

const PHRASES = [
  "MARCUS",
  "MARKUS",
  "MARK US",
  "HEY MARCUS",
  "HI MARCUS",
  "HELLO MARCUS",
  "MARCUSSS",
];

function tokenizeWord(word, prefixMark) {
  let rest = prefixMark + word;
  const out = [];
  while (rest.length > 0) {
    let hit = null;
    for (let len = rest.length; len >= 1; len -= 1) {
      const candidate = rest.slice(0, len);
      if (tokens.has(candidate)) {
        hit = candidate;
        break;
      }
    }
    if (!hit) return null;
    out.push(hit);
    rest = rest.slice(hit.length);
  }
  return out;
}

function tokenizePhrase(phrase, prefixMark) {
  const pieces = [];
  for (const word of phrase.split(/\s+/)) {
    const sub = tokenizeWord(word, prefixMark);
    if (!sub) return null;
    pieces.push(...sub);
  }
  return pieces;
}

const hasWordMark = [...tokens].some((t) => t.startsWith("\u2581"));
const mark = hasWordMark ? "\u2581" : "";

const keywords = [];
for (const phrase of PHRASES) {
  const pieces = tokenizePhrase(phrase, mark);
  if (!pieces || pieces.length === 0) {
    console.log(`skip (no tokens): ${phrase}`);
    continue;
  }
  keywords.push(`${pieces.join(" ")} :2.0 #0.35 @${phrase}`);
}

if (keywords.length === 0) {
  console.error("could not build a single keyword from tokens.txt");
  process.exit(1);
}

fs.writeFileSync(path.join(outDir, "keywords.txt"), keywords.join("\n") + "\n");
fs.writeFileSync(path.join(outDir, "keywords-inline.txt"), keywords.join("/") + "\n");
console.log(`keywords ready (${keywords.length}):`);
console.log(keywords.join("\n"));
