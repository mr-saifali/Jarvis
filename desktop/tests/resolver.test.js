const test = require("node:test");
const assert = require("node:assert/strict");
const resolver = require("../renderer/resolver");

test("resolves domains, HTTPS upgrade and known sites", () => {
  assert.equal(resolver.resolve("example.com/path"), "https://example.com/path");
  assert.equal(resolver.resolve("http://example.com"), "https://example.com");
  assert.equal(resolver.resolve("browser me YouTube kholo"), "https://www.youtube.com");
  assert.equal(resolver.resolve("browser me Wikipedia kholo"), "https://en.wikipedia.org");
});

test("handles Hinglish site search and Google fallback", () => {
  assert.match(resolver.resolve("youtube pe cricket"), /^https:\/\/www\.youtube\.com\/results\?search_query=cricket/);
  assert.match(resolver.resolve("wikipedia pe Einstein"), /Special:Search\?search=Einstein/);
  assert.match(resolver.resolve("browser me cricket"), /^https:\/\/www\.google\.com\/search\?q=/);
  assert.match(resolver.resolve("ncert class 10 science"), /google\.com\/search/);
});

test("blocks unsafe schemes and detects explicit URLs", () => {
  assert.match(resolver.resolve("javascript:alert(1)"), /^https:\/\/www\.google\.com\/search\?q=/);
  assert.match(resolver.resolve("file:///etc/passwd"), /^https:\/\/www\.google\.com\/search\?q=/);
  assert.equal(resolver.isUrlLike("open example.com"), true);
  assert.equal(resolver.isUrlLike("youtube pe cricket"), false);
});
