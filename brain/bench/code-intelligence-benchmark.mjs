import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { performance } from "node:perf_hooks";
import { spawnSync } from "node:child_process";
import { CodeIntelligence, CODE_READ_CONFIRMATION } from "../src/code-intelligence.mjs";

const rg = spawnSync("rg", ["--version"], { encoding: "utf8" });
if (rg.status !== 0) throw new Error("This benchmark requires ripgrep (rg) on PATH; no result was fabricated.");
const root = mkdtempSync(path.join(tmpdir(), "jarvis-code-benchmark-"));
const owner = "device:benchmark";
const confirmation = CODE_READ_CONFIRMATION;
const code = new CodeIntelligence({
  env: {
    JARVIS_CODE_INTELLIGENCE: "true",
    JARVIS_CODE_ROOT: root,
    JARVIS_CODE_OWNERS: JSON.stringify([owner])
  }
});
const read = { owner, confirmation };
const results = { mode: "local_real_ripgrep", liveProvider: false, apiExpenditure: 0, tasks: {} };

function percentile(values, fraction) {
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.min(sorted.length - 1, Math.ceil(sorted.length * fraction) - 1)] || 0;
}

async function timedSearch(query, scope = "") {
  const started = performance.now();
  const result = await code.search({ ...read, query, path: scope, limit: 100 });
  return { result, ms: performance.now() - started };
}

try {
  mkdirSync(path.join(root, "src"), { recursive: true });
  mkdirSync(path.join(root, "node_modules", "excluded"), { recursive: true });
  for (let index = 0; index < 40; index += 1) {
    const needle = index < 3 ? `benchmark-needle-${index}` : `ordinary-${index}`;
    writeFileSync(path.join(root, "src", `file-${index}.mjs`), [
      'import { value } from "./value.mjs";',
      `export function task${index}() { return "${needle}"; }`,
      ...Array.from({ length: 20 }, (_, line) => `const line${line} = ${line};`),
      ""
    ].join("\n"));
  }
  writeFileSync(path.join(root, "src", "value.mjs"), "export const value = 1;\n");
  writeFileSync(path.join(root, ".env"), "benchmark-needle-0=must-not-appear\n");
  writeFileSync(path.join(root, "node_modules", "excluded", "hidden.mjs"), "benchmark-needle-0\n");

  const warmup = await timedSearch("benchmark-needle-0");
  if (warmup.result.matches.length !== 1 || warmup.result.matches[0].path !== "src/file-0.mjs") {
    throw new Error("Benchmark fixture retrieval correctness failed during warmup.");
  }
  const samples = [];
  let retrievalCorrect = true;
  for (let index = 0; index < 15; index += 1) {
    const { result, ms } = await timedSearch(`benchmark-needle-${index % 3}`);
    samples.push(ms);
    const expected = `src/file-${index % 3}.mjs`;
    retrievalCorrect &&= result.matches.length === 1 && result.matches[0].path === expected;
    retrievalCorrect &&= !JSON.stringify(result).includes("must-not-appear");
  }
  results.tasks.literalRetrieval = {
    iterations: samples.length,
    correctness: retrievalCorrect,
    p50Ms: Number(percentile(samples, 0.5).toFixed(3)),
    p95Ms: Number(percentile(samples, 0.95).toFixed(3)),
    minMs: Number(Math.min(...samples).toFixed(3)),
    maxMs: Number(Math.max(...samples).toFixed(3)),
    fixtureSourceFiles: 41,
    fixtureExcludedFiles: 2,
    note: "Small temporary local fixture (41 source files plus 2 excluded files); not a repository-scale or model-quality benchmark."
  };

  const scoped = await timedSearch("benchmark-needle-1", "src");
  results.tasks.scopedRetrieval = {
    correctness: scoped.result.matches.length === 1 && scoped.result.matches[0].path === "src/file-1.mjs",
    durationMs: Number(scoped.ms.toFixed(3))
  };
  const outline = await code.outline({ ...read, path: "src/file-0.mjs" });
  const dependencies = await code.dependencies({ ...read, path: "src/file-0.mjs" });
  results.tasks.staticExtraction = {
    correctness: outline.symbols.some((symbol) => symbol.name === "task0") && dependencies.dependencies.some((dependency) => dependency.specifier === "./value.mjs"),
    semantic: false,
    note: "Heuristic regex extraction only; not AST/LSP accuracy."
  };
  let authorizationCorrect = true;
  try { await code.search({ owner: "device:not-allowlisted", confirmation, query: "benchmark-needle-0" }); authorizationCorrect = false; } catch (error) { authorizationCorrect &&= error.status === 403; }
  try { await code.search({ owner, query: "benchmark-needle-0" }); authorizationCorrect = false; } catch (error) { authorizationCorrect &&= error.code === "CONFIRMATION_REQUIRED"; }
  results.tasks.authorizationAndExclusions = { correctness: authorizationCorrect };
  results.allCorrect = Object.values(results.tasks).every((task) => task.correctness === true);
  console.log(JSON.stringify(results, null, 2));
  if (!results.allCorrect) process.exitCode = 1;
} finally {
  rmSync(root, { recursive: true, force: true });
}
