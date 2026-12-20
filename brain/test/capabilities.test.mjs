import test from "node:test";
import assert from "node:assert/strict";
import {
  getStockPrice,
  getWikipediaSummary,
  readRssFeed,
  getYoutubeTranscript,
  youtubeVideoId,
  utilitySkills
} from "../src/skills/utility-skills.mjs";
import { webSearch } from "../src/skills/web-skills.mjs";
import { executeNaturalSkill } from "../src/skills/natural-command.mjs";

const realFetch = globalThis.fetch;

async function withFetch(fake, run) {
  globalThis.fetch = fake;
  try {
    return await run();
  } finally {
    globalThis.fetch = realFetch;
  }
}

const jsonResponse = (payload, ok = true, status = 200) => ({
  ok,
  status,
  json: async () => payload,
  text: async () => JSON.stringify(payload)
});
const textResponse = (body, ok = true, status = 200) => ({
  ok,
  status,
  json: async () => { throw new Error("not json"); },
  text: async () => body
});

test("utility registry exposes the new capability skills", () => {
  const names = utilitySkills.map((s) => s.name);
  for (const expected of ["get_stock_price", "get_wikipedia", "read_rss", "youtube_transcript"]) {
    assert.ok(names.includes(expected), `missing skill ${expected}`);
  }
});

test("getStockPrice parses Yahoo chart response", async () => {
  const data = await withFetch(async () =>
    jsonResponse({
      chart: {
        result: [{
          meta: {
            regularMarketPrice: 2500.5, currency: "INR", longName: "Reliance Industries",
            exchangeName: "NSE", marketState: "REGULAR", chartPreviousClose: 2450
          },
          indicators: { quote: [{ close: [2450, 2500.5] }] }
        }]
      }
    }), () => getStockPrice({ symbol: "reliance.ns" }));
  assert.equal(data.symbol, "RELIANCE.NS");
  assert.equal(data.price, "2500.5 INR");
  assert.equal(data.changePercent, 2.06);
  assert.equal(data.exchange, "NSE");
});

test("getStockPrice rejects invalid/empty symbols honestly", async () => {
  assert.match((await getStockPrice({ symbol: "" })).error, /ticker symbol/);
  assert.match((await getStockPrice({ symbol: "a b c!" })).error, /ticker symbol/);
});

test("getStockPrice reports provider failure instead of inventing a price", async () => {
  const data = await withFetch(async () => jsonResponse({}, false, 404),
    () => getStockPrice({ symbol: "ZZZZ.NS" }));
  assert.match(data.error, /HTTP 404/);
});

test("getWikipediaSummary returns intro extract for a direct hit", async () => {
  const data = await withFetch(async (url) => {
    const u = String(url);
    if (u.includes("prop=info")) return jsonResponse({ query: { pages: { 1: { title: "Patna" } } } });
    if (u.includes("prop=extracts")) {
      return jsonResponse({ query: { pages: { 1: { title: "Patna", extract: "Patna is the capital of Bihar." } } } });
    }
    return jsonResponse({});
  }, () => getWikipediaSummary({ query: "Patna" }));
  assert.equal(data.title, "Patna");
  assert.match(data.extract, /capital of Bihar/);
  assert.match(data.url, /Patna/);
});

test("getWikipediaSummary falls back to search when the title misses", async () => {
  const data = await withFetch(async (url) => {
    const u = String(url);
    if (u.includes("prop=info")) return jsonResponse({ query: { pages: { "-1": { missing: "" } } } });
    if (u.includes("list=search")) return jsonResponse({ query: { search: [{ title: "Marie Curie" }] } });
    if (u.includes("prop=extracts")) {
      return jsonResponse({ query: { pages: { 1: { title: "Marie Curie", extract: "Marie Curie was a physicist." } } } });
    }
    return jsonResponse({});
  }, () => getWikipediaSummary({ query: "marie curie scientist" }));
  assert.equal(data.title, "Marie Curie");
});

test("getWikipediaSummary errors when nothing matches", async () => {
  const data = await withFetch(async (url) => {
    const u = String(url);
    if (u.includes("list=search")) return jsonResponse({ query: { search: [] } });
    return jsonResponse({ query: { pages: { "-1": { missing: "" } } } });
  }, () => getWikipediaSummary({ query: "zzzznothing" }));
  assert.match(data.error, /no article matching/);
});

test("readRssFeed parses RSS items", async () => {
  const xml = `<rss version="2.0"><channel><title>Example</title>
    <item><title>First &amp; headline</title><link>https://example.com/1</link><pubDate>Mon, 01 Jan 2024 00:00:00 GMT</pubDate></item>
    <item><title>Second</title><link>https://example.com/2</link><pubDate>Tue</pubDate></item>
  </channel></rss>`;
  const fetchImpl = async () => textResponse(xml);
  const data = await readRssFeed({ url: "https://example.com/feed.xml", count: 1, fetchImpl });
  assert.equal(data.count, 1);
  assert.equal(data.items[0].title, "First & headline");
  assert.equal(data.items[0].link, "https://example.com/1");
});

test("readRssFeed parses Atom entries and rejects non-http urls", async () => {
  const xml = `<feed><entry><title>Atom one</title><link href="https://example.com/a"/><updated>2024-01-01</updated></entry></feed>`;
  const fetchImpl = async () => textResponse(xml);
  const data = await readRssFeed({ url: "http://example.com/atom", fetchImpl });
  assert.equal(data.items[0].title, "Atom one");
  assert.equal(data.items[0].link, "https://example.com/a");
  assert.match((await readRssFeed({ url: "ftp://x/feed" })).error, /http\(s\)/);
});

test("youtubeVideoId extracts ids from common URL shapes", () => {
  assert.equal(youtubeVideoId("dQw4w9WgXcQ"), "dQw4w9WgXcQ");
  assert.equal(youtubeVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=9s"), "dQw4w9WgXcQ");
  assert.equal(youtubeVideoId("https://youtu.be/dQw4w9WgXcQ?si=xyz"), "dQw4w9WgXcQ");
  assert.equal(youtubeVideoId("https://www.youtube.com/shorts/dQw4w9WgXcQ"), "dQw4w9WgXcQ");
  assert.equal(youtubeVideoId("https://example.com/watch"), null);
  assert.equal(youtubeVideoId(""), null);
});

test("getYoutubeTranscript joins timedtext segments", async () => {
  const data = await withFetch(async (url) => {
    if (String(url).includes("fmt=json3") && String(url).includes("lang=en")) {
      return jsonResponse({
        events: [{ segs: [{ utf8: "Hello " }, { utf8: "world" }] }, { segs: [{ utf8: "\nthis is a test" }] }]
      });
    }
    return jsonResponse({}, false, 404);
  }, () => getYoutubeTranscript({ url: "https://youtu.be/dQw4w9WgXcQ" }));
  assert.equal(data.videoId, "dQw4w9WgXcQ");
  assert.match(data.transcript, /Hello world this is a test/);
});

test("getYoutubeTranscript errors cleanly when no captions exist", async () => {
  const data = await withFetch(async (url) => {
    const u = String(url);
    if (u.includes("type=list")) return textResponse("<transcript></transcript>");
    return jsonResponse({ events: [] });
  }, () => getYoutubeTranscript({ videoId: "dQw4w9WgXcQ" }));
  assert.match(data.error, /No captions/);
});

test("webSearch parses DuckDuckGo HTML results and decodes uddg urls", async () => {
  const html = `<html><body>
    <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fstory%3Fa%3D1&amp;rut=abc">Example &amp; Story</a>
    <a class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fstory">A short snippet here.</a>
    <a class="result__a" href="https://two.example.org/page">Second Result</a>
    <a class="result__snippet" href="https://two.example.org/page">Second snippet.</a>
  </body></html>`;
  const data = await withFetch(async () => textResponse(html), () => webSearch({ query: "example story", count: 5 }));
  assert.equal(data.source, "duckduckgo-html");
  assert.equal(data.count, 2);
  assert.equal(data.results[0].title, "Example & Story");
  assert.equal(data.results[0].url, "https://example.com/story?a=1");
  assert.equal(data.results[0].text, "A short snippet here.");
  assert.equal(data.results[1].url, "https://two.example.org/page");
});

test("natural chat routes stock price questions to the skill", async () => {
  const result = await withFetch(async () =>
    jsonResponse({
      chart: {
        result: [{
          meta: { regularMarketPrice: 100, currency: "USD", shortName: "Apple", chartPreviousClose: 98 },
          indicators: { quote: [{ close: [98, 100] }] }
        }]
      }
    }), () => executeNaturalSkill({}, "stock price of AAPL"));
  assert.equal(result.skill, "stock_price");
  assert.match(result.summary, /100 USD/);
});

test("natural chat routes who-is questions to Wikipedia", async () => {
  const result = await withFetch(async (url) => {
    const u = String(url);
    if (u.includes("prop=info")) return jsonResponse({ query: { pages: { 1: { title: "Marie Curie" } } } });
    if (u.includes("prop=extracts")) {
      return jsonResponse({ query: { pages: { 1: { title: "Marie Curie", extract: "Marie Curie was a pioneering physicist and chemist." } } } });
    }
    return jsonResponse({});
  }, () => executeNaturalSkill({}, "Who is Marie Curie?"));
  assert.equal(result.skill, "wikipedia");
  assert.match(result.summary, /Marie Curie/);
});
