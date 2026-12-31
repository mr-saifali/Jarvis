import test from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, writeFileSync, chmodSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { obscuraFetch, obscuraStatus } from "../src/skills/obscura.mjs";
import { readWebPage, webSearch } from "../src/skills/web-skills.mjs";

function fakeObscura(html, logPath) {
  const dir = mkdtempSync(join(tmpdir(), "obscura-stub-"));
  const bin = join(dir, "obscura-stub.sh");
  const body = JSON.stringify(String(html));
  const log = logPath ? `printf '%s\\n' "$*" >> ${logPath}\n` : "";
  writeFileSync(bin, `#!/bin/sh
${log}node -e 'process.stdout.write(JSON.parse(process.argv[1]))' ${JSON.stringify(body)}
`);
  chmodSync(bin, 0o755);
  return { dir, bin };
}

test("obscura disabled by default, status is honest", () => {
  const s = obscuraStatus({});
  assert.equal(s.enabled, false);
  assert.equal(s.mode, "off");
  assert.equal(s.ok, true);
});

test("obscura refuses private/internal URLs (SSRF guard)", async () => {
  for (const url of ["http://localhost/admin", "http://127.0.0.1:8080/", "http://192.168.1.1/", "file:///etc/passwd"]) {
    const r = await obscuraFetch(url, { env: { OBSCURA_BIN: "/bin/echo" } });
    assert.equal(r.ok, false);
    assert.match(r.reason, /private|http\(s\)/i);
  }
});

test("obscura CLI fetch returns HTML with engine tag and timing", async () => {
  const { dir, bin } = fakeObscura("<html><title>Obscura Test</title><body>Fast page</body></html>");
  try {
    const r = await obscuraFetch("https://example.com/page", { env: { OBSCURA_BIN: bin } });
    assert.equal(r.ok, true);
    assert.equal(r.engine, "obscura-cli");
    assert.match(r.text, /Fast page/);
    assert.ok(Number.isFinite(r.ms));
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("readWebPage uses Obscura when configured, extracts text/title/links", async () => {
  const html = `<html><head><title>Obscura News</title></head><body>
    <script>var secret = "ignore me";</script>
    <p>Hello from the fast engine.</p>
    <a href="https://example.com/next">Next</a></body></html>`;
  const { dir, bin } = fakeObscura(html);
  try {
    const r = await readWebPage({
      url: "https://example.com/news",
      env: { OBSCURA_BIN: bin },
      fetchImpl: async () => { throw new Error("fallback should not be called"); }
    });
    assert.equal(r.title, "Obscura News");
    assert.match(r.content, /Hello from the fast engine/);
    assert.doesNotMatch(r.content, /ignore me/);
    assert.equal(r.links[0].url, "https://example.com/next");
    assert.equal(r.engine, "obscura-cli");
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("webSearch uses Obscura for fast SERP loading when configured", async () => {
  const html = `<html><body>
    <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Ffast">Fast Result</a>
    <a class="result__snippet">Snippet from Obscura</a>
  </body></html>`;
  const { dir, bin } = fakeObscura(html);
  try {
    const r = await webSearch({ query: "fast engine", env: { OBSCURA_BIN: bin } });
    assert.equal(r.source, "obscura-duckduckgo-html");
    assert.equal(r.engine, "obscura-cli");
    assert.equal(r.results[0].url, "https://example.com/fast");
    assert.match(r.answer, /Snippet from Obscura/);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("readWebPage falls back cleanly when Obscura fails", async () => {
  const { dir, bin } = fakeObscura("");
  try {
    const r = await readWebPage({
      url: "https://example.com/fallback",
      env: { OBSCURA_BIN: bin },
      fetchImpl: async () => ({ ok: true, text: async () => "<html><title>Fallback</title><body>Plain fetch</body></html>" })
    });
    assert.equal(r.title, "Fallback");
    assert.match(r.content, /Plain fetch/);
    assert.equal(r.engine, undefined);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
