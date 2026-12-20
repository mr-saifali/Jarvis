/**
 * MARCUS — Utility Skills
 * Weather, News, Translation, Units, Dictionary, Math, OCR, etc.
 * Sab free APIs use karte hain (no API key needed for most)
 */

import { evaluateMathExpression } from "./math-expression.mjs";
import { fetchPublic } from "../security/public-fetch.mjs";

// ═══════════════════════════════════════════
// WEATHER (Open-Meteo — free, no key)
// ═══════════════════════════════════════════
export async function getWeather({ city = "Patna", lat, lon }) {
  try {
    // Geocode city to coordinates
    let latitude = lat, longitude = lon;
    if (!latitude || !longitude) {
      const geoRes = await fetch(
        `https://geocoding-api.open-meteo.com/v1/search?name=${encodeURIComponent(city)}&count=1`
      );
      const geoData = await geoRes.json();
      if (!geoData.results?.length) return { error: `City "${city}" not found` };
      latitude = geoData.results[0].latitude;
      longitude = geoData.results[0].longitude;
    }

    const res = await fetch(
      `https://api.open-meteo.com/v1/forecast?latitude=${latitude}&longitude=${longitude}&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m&daily=temperature_2m_max,temperature_2m_min,weather_code,precipitation_probability_max&timezone=auto`
    );
    const data = await res.json();

    const weatherCodes = {
      0: "Clear sky", 1: "Mainly clear", 2: "Partly cloudy", 3: "Overcast",
      45: "Fog", 48: "Rime fog", 51: "Light drizzle", 53: "Drizzle",
      55: "Dense drizzle", 61: "Light rain", 63: "Rain", 65: "Heavy rain",
      71: "Light snow", 73: "Snow", 75: "Heavy snow", 80: "Rain showers",
      81: "Heavy showers", 82: "Violent showers", 95: "Thunderstorm"
    };

    const c = data.current;
    const d = data.daily;
    const code = c.weather_code;

    return {
      city,
      temperature: `${c.temperature_2m}°C`,
      feels_like: `${c.apparent_temperature}°C`,
      humidity: `${c.relative_humidity_2m}%`,
      wind: `${c.wind_speed_10m} km/h`,
      condition: weatherCodes[code] || "Unknown",
      icon: weatherIcon(code),
      today_high: `${d.temperature_2m_max[0]}°C`,
      today_low: `${d.temperature_2m_min[0]}°C`,
      precipitation: `${d.precipitation_probability_max[0]}%`,
      forecast: d.time.slice(0, 5).map((date, i) => ({
        date,
        high: `${d.temperature_2m_max[i]}°C`,
        low: `${d.temperature_2m_min[i]}°C`,
        condition: weatherCodes[d.weather_code[i]] || "Unknown",
        icon: weatherIcon(d.weather_code[i])
      }))
    };
  } catch (err) {
    return { error: `Weather fetch failed: ${err.message}` };
  }
}

function weatherIcon(code) {
  if (code === 0 || code === 1) return "☀️";
  if (code === 2 || code === 3) return "☁️";
  if (code === 45 || code === 48) return "🌫️";
  if (code >= 51 && code <= 57) return "🌧️";
  if (code >= 61 && code <= 67) return "🌧️";
  if (code >= 71 && code <= 77) return "🌨️";
  if (code >= 80 && code <= 82) return "🌦️";
  if (code >= 95) return "⛈️";
  return "🌤️";
}

// ═══════════════════════════════════════════
// NEWS (Multiple free sources)
// ═══════════════════════════════════════════
export async function getNews({ category = "general", country = "in", count = 5 }) {
  try {
    // Use Google News RSS (free, no key)
    const rssCategories = {
      general: "topstories",
      technology: "technology",
      sports: "sports",
      business: "business",
      entertainment: "entertainment",
      health: "health",
      science: "science"
    };
    const cat = rssCategories[category] || "topstories";
    const res = await fetch(
      `https://news.google.com/rss/search?q=${cat}+india&hl=en-IN&gl=IN&ceid=IN:en`,
      { headers: { "User-Agent": "Mozilla/5.0" } }
    );
    const xml = await res.text();

    // Parse RSS items
    const items = [];
    const itemRegex = /<item>([\s\S]*?)<\/item>/g;
    let match;
    while ((match = itemRegex.exec(xml)) && items.length < count) {
      const item = match[1];
      const title = item.match(/<title>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?<\/title>/)?.[1] || "";
      const link = item.match(/<link>(.*?)<\/link>/)?.[1] || "";
      const pubDate = item.match(/<pubDate>(.*?)<\/pubDate>/)?.[1] || "";
      const source = item.match(/<source[^>]*>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?<\/source>/)?.[1] || "Google News";
      if (title) items.push({ title: title.trim(), link: link.trim(), date: pubDate, source: source.trim() });
    }

    return { category, count: items.length, articles: items };
  } catch (err) {
    return { error: `News fetch failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// TRANSLATION (MyMemory — free, no key)
// ═══════════════════════════════════════════
export async function translate({ text, from = "auto", to = "en" }) {
  try {
    const res = await fetch(
      `https://api.mymemory.translated.net/get?q=${encodeURIComponent(text)}&langpair=${from}|${to}`
    );
    const data = await res.json();
    if (data.responseStatus === 200) {
      return {
        original: text,
        translated: data.responseData.translatedText,
        from,
        to,
        confidence: data.responseData.match
      };
    }
    return { error: "Translation failed" };
  } catch (err) {
    return { error: `Translation error: ${err.message}` };
  }
}

export function getSupportedLanguages() {
  return {
    hi: "Hindi", en: "English", bn: "Bengali", te: "Telugu", ta: "Tamil",
    mr: "Marathi", gu: "Gujarati", kn: "Kannada", ml: "Malayalam",
    pa: "Punjabi", ur: "Urdu", es: "Spanish", fr: "French", de: "German",
    ja: "Japanese", ko: "Korean", zh: "Chinese", ar: "Arabic", pt: "Portuguese",
    ru: "Russian", it: "Italian", tr: "Turkish"
  };
}

// ═══════════════════════════════════════════
// UNIT CONVERTER
// ═══════════════════════════════════════════
export function convertUnit({ value, from, to }) {
  const conversions = {
    // Length
    "km->mi": v => v * 0.621371, "mi->km": v => v * 1.60934,
    "m->ft": v => v * 3.28084, "ft->m": v => v * 0.3048,
    "cm->in": v => v * 0.393701, "in->cm": v => v * 2.54,
    // Weight
    "kg->lb": v => v * 2.20462, "lb->kg": v => v * 0.453592,
    "g->oz": v => v * 0.035274, "oz->g": v => v * 28.3495,
    // Temperature
    "c->f": v => (v * 9/5) + 32, "f->c": v => (v - 32) * 5/9,
    "c->k": v => v + 273.15, "k->c": v => v - 273.15,
    // Speed
    "kmh->mph": v => v * 0.621371, "mph->kmh": v => v * 1.60934,
    // Data
    "gb->mb": v => v * 1024, "mb->gb": v => v / 1024,
    "tb->gb": v => v * 1024, "gb->tb": v => v / 1024,
    // Time
    "h->min": v => v * 60, "min->h": v => v / 60,
    "h->days": v => v / 24, "days->h": v => v * 24,
    "min->days": v => v / 1440, "days->min": v => v * 1440,
    "days->hours": v => v * 24, "hours->days": v => v / 24,
  };

  const key = `${from}->${to}`;
  const fn = conversions[key];
  if (!fn) return { error: `Conversion ${from}→${to} not supported` };

  const result = fn(Number(value));
  return {
    input: `${value} ${from}`,
    output: `${result.toFixed(4).replace(/\.?0+$/, '')} ${to}`,
    formula: `${value} ${from} = ${result.toFixed(4)} ${to}`
  };
}

// ═══════════════════════════════════════════
// DICTIONARY (Free Dictionary API)
// ═══════════════════════════════════════════
export async function defineWord({ word }) {
  try {
    const res = await fetch(
      `https://api.dictionaryapi.dev/api/v2/entries/en/${encodeURIComponent(word)}`
    );
    if (!res.ok) return { error: `Word "${word}" not found` };
    const data = await res.json();
    const entry = data[0];

    const meanings = (entry.meanings || []).slice(0, 3).map(m => ({
      partOfSpeech: m.partOfSpeech,
      definitions: (m.definitions || []).slice(0, 2).map(d => ({
        definition: d.definition,
        example: d.example || null
      }))
    }));

    return {
      word: entry.word,
      phonetic: entry.phonetic || entry.phonetics?.[0]?.text || "",
      meanings,
      origin: entry.origin?.etymology || null
    };
  } catch (err) {
    return { error: `Dictionary error: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// MATH SOLVER (Step-by-step)
// ═══════════════════════════════════════════
export function solveMath({ expression }) {
  try {
    const result = evaluateMathExpression(expression);
    const cleanExpression = String(expression).trim();
    return {
      expression: cleanExpression,
      result: Number(result.toFixed(10)),
      steps: generateMathSteps(cleanExpression, result)
    };
  } catch (err) {
    return { error: `Math error: ${err.message}` };
  }
}

function generateMathSteps(expr, result) {
  const steps = [`Expression: ${expr}`];
  // Simple step detection
  if (expr.includes('+')) steps.push("Perform addition");
  if (expr.includes('-')) steps.push("Perform subtraction");
  if (expr.includes('*')) steps.push("Perform multiplication");
  if (expr.includes('/')) steps.push("Perform division");
  steps.push(`Result: ${result}`);
  return steps;
}

// ═══════════════════════════════════════════
// THESAURUS (Free)
// ═══════════════════════════════════════════
export async function findSynonyms({ word }) {
  try {
    const res = await fetch(
      `https://api.datamuse.com/words?rel_syn=${encodeURIComponent(word)}&max=10`
    );
    const data = await res.json();
    return {
      word,
      synonyms: data.map(d => d.word),
      count: data.length
    };
  } catch (err) {
    return { error: `Synonym error: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// IP & LOCATION INFO
// ═══════════════════════════════════════════
export async function getIPInfo() {
  try {
    const res = await fetch("https://ipapi.co/json/");
    const data = await res.json();
    return {
      ip: data.ip,
      city: data.city,
      region: data.region,
      country: data.country_name,
      latitude: data.latitude,
      longitude: data.longitude,
      isp: data.org,
      timezone: data.timezone
    };
  } catch (err) {
    return { error: `IP lookup failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// RANDOM / FUN
// ═══════════════════════════════════════════
export async function getJoke() {
  try {
    const res = await fetch("https://official-joke-api.appspot.com/random_joke");
    const data = await res.json();
    return { setup: data.setup, punchline: data.punchline };
  } catch (err) {
    return { error: "Joke unavailable" };
  }
}

export async function getFact() {
  try {
    const res = await fetch("https://uselessfacts.jsph.pl/api/v2/facts/random?language=en");
    const data = await res.json();
    return { fact: data.text };
  } catch (err) {
    return { error: "Fact unavailable" };
  }
}

// ═══════════════════════════════════════════
// CURRENCY (approximate rates)
// ═══════════════════════════════════════════
export async function convertCurrency({ amount, from = "USD", to = "INR" }) {
  try {
    const res = await fetch(`https://api.exchangerate-api.com/v4/latest/${from}`);
    const data = await res.json();
    const rate = data.rates[to];
    if (!rate) return { error: `Currency ${to} not found` };
    return {
      amount,
      from,
      to,
      rate,
      result: (amount * rate).toFixed(2),
      timestamp: data.time_last_updated
    };
  } catch (err) {
    return { error: `Currency conversion failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// STOCK PRICE (Yahoo chart API — free, no key)
// ═══════════════════════════════════════════
export async function getStockPrice({ symbol = "" } = {}) {
  const sym = String(symbol || "").trim().toUpperCase();
  if (!/^[A-Z0-9.\-^=&]{1,20}$/.test(sym)) {
    return { error: "Provide a ticker symbol like RELIANCE, AAPL or BTC-USD. For NSE use the .NS suffix (e.g. RELIANCE.NS), BSE .BO." };
  }
  try {
    const res = await fetch(
      `https://query1.finance.yahoo.com/v8/finance/chart/${encodeURIComponent(sym)}?interval=1d&range=5d`,
      { headers: { "User-Agent": "Mozilla/5.0" } }
    );
    if (!res.ok) return { error: `Stock fetch failed for ${sym} (HTTP ${res.status}). Check the symbol; NSE = .NS, BSE = .BO.` };
    const data = await res.json();
    const result = data?.chart?.result?.[0];
    const meta = result?.meta;
    if (!meta || typeof meta.regularMarketPrice !== "number") {
      return { error: `No market data returned for ${sym}. Check the symbol; NSE = .NS, BSE = .BO.` };
    }
    const closes = (result.indicators?.quote?.[0]?.close || []).filter((v) => typeof v === "number");
    const prev = closes.length > 1 ? closes[closes.length - 2] : meta.chartPreviousClose;
    const price = meta.regularMarketPrice;
    const change = typeof prev === "number" && prev > 0 ? ((price - prev) / prev) * 100 : null;
    return {
      symbol: sym,
      name: meta.longName || meta.shortName || sym,
      exchange: meta.exchangeName || "",
      price: `${price} ${meta.currency || ""}`.trim(),
      previousClose: typeof prev === "number" ? `${prev} ${meta.currency || ""}`.trim() : null,
      changePercent: change === null ? null : Number(change.toFixed(2)),
      marketState: meta.marketState || null
    };
  } catch (err) {
    return { error: `Stock fetch failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// WIKIPEDIA SUMMARY (MediaWiki API — free, no key)
// ═══════════════════════════════════════════
export async function getWikipediaSummary({ query = "" } = {}) {
  const q = String(query || "").trim().slice(0, 200);
  if (!q) return { error: "Provide a topic to look up on Wikipedia." };
  const api = "https://en.wikipedia.org/w/api.php";
  try {
    let title = q;
    const probe = await fetch(`${api}?action=query&format=json&redirects=1&prop=info&inprop=url&titles=${encodeURIComponent(q)}`);
    const probeData = await probe.json();
    const firstPage = Object.values(probeData?.query?.pages || {})[0];
    if (!firstPage || firstPage.missing !== undefined) {
      const searchRes = await fetch(`${api}?action=query&format=json&list=search&srsearch=${encodeURIComponent(q)}&srlimit=1`);
      const searchData = await searchRes.json();
      const hit = searchData?.query?.search?.[0];
      if (!hit) return { error: `Wikipedia has no article matching "${q}".` };
      title = hit.title;
    } else {
      title = firstPage.title;
    }
    const res = await fetch(`${api}?action=query&format=json&redirects=1&prop=extracts&explaintext=1&exintro=1&titles=${encodeURIComponent(title)}`);
    const data = await res.json();
    const page = Object.values(data?.query?.pages || {})[0];
    if (!page || page.missing !== undefined) return { error: `Wikipedia article "${title}" was not found.` };
    const extract = String(page.extract || "").trim();
    if (!extract) return { error: `Wikipedia article "${page.title}" has no readable summary text.` };
    return {
      title: page.title,
      url: `https://en.wikipedia.org/wiki/${encodeURIComponent(String(page.title).replace(/ /g, "_"))}`,
      extract: extract.slice(0, 4000),
      truncated: extract.length > 4000
    };
  } catch (err) {
    return { error: `Wikipedia fetch failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// RSS / ATOM READER (any public feed URL)
// ═══════════════════════════════════════════
function decodeXmlEntities(text) {
  return String(text || "")
    .replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, "$1")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/<[^>]+>/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

export async function readRssFeed({ url = "", count = 5, fetchImpl = fetchPublic } = {}) {
  const target = String(url || "").trim();
  if (!/^https?:\/\//i.test(target)) return { error: "Provide an http(s) RSS or Atom feed URL." };
  const limit = Math.max(1, Math.min(20, Number.isFinite(Number(count)) ? Math.floor(Number(count)) : 5));
  try {
    const res = await fetchImpl(target, { timeoutMs: 12_000, maxBytes: 1_000_000 });
    if (!res.ok) return { error: `Feed fetch failed: HTTP ${res.status}` };
    const xml = await res.text();
    const items = [];
    const rssItems = [...xml.matchAll(/<item>([\s\S]*?)<\/item>/gi)];
    if (rssItems.length) {
      for (const m of rssItems.slice(0, limit)) {
        const item = m[1];
        const title = decodeXmlEntities(item.match(/<title>([\s\S]*?)<\/title>/i)?.[1] || "");
        const link = decodeXmlEntities(item.match(/<link>([\s\S]*?)<\/link>/i)?.[1] || "");
        const date = decodeXmlEntities(item.match(/<(?:pubDate|date)>([\s\S]*?)<\/(?:pubDate|date)>/i)?.[1] || "");
        if (title) items.push({ title, link, date });
      }
    } else {
      const entries = [...xml.matchAll(/<entry>([\s\S]*?)<\/entry>/gi)];
      for (const m of entries.slice(0, limit)) {
        const entry = m[1];
        const title = decodeXmlEntities(entry.match(/<title[^>]*>([\s\S]*?)<\/title>/i)?.[1] || "");
        const alternate = entry.match(/<link[^>]+\bhref="([^"]+)"[^>]*>/i);
        const link = alternate ? decodeXmlEntities(alternate[1]) : "";
        const date = decodeXmlEntities(entry.match(/<(?:published|updated)>([\s\S]*?)<\/(?:published|updated)>/i)?.[1] || "");
        if (title) items.push({ title, link, date });
      }
    }
    return { url: target, count: items.length, items };
  } catch (err) {
    return { error: `Feed fetch failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// YOUTUBE TRANSCRIPT (timedtext — free, no key; best effort)
// ═══════════════════════════════════════════
export function youtubeVideoId(input) {
  const s = String(input || "").trim();
  if (/^[A-Za-z0-9_-]{11}$/.test(s)) return s;
  const m = s.match(/(?:youtube\.com\/(?:watch\?[^#]*v=|shorts\/|embed\/|live\/)|youtu\.be\/)([A-Za-z0-9_-]{11})/);
  return m ? m[1] : null;
}

function timedtextJsonToText(data) {
  const parts = [];
  for (const ev of data?.events || []) {
    const text = (ev.segs || []).map((seg) => seg.utf8 || "").join("").replace(/\s+/g, " ").trim();
    if (text) parts.push(text);
  }
  return parts.join(" ").replace(/\s+/g, " ").trim();
}

async function fetchTimedtextJson(url) {
  const res = await fetch(url, { headers: { "User-Agent": "Mozilla/5.0" } });
  if (!res.ok) return null;
  return res.json().catch(() => null);
}

export async function getYoutubeTranscript({ url = "", videoId = "" } = {}) {
  const id = youtubeVideoId(videoId) || youtubeVideoId(url);
  if (!id) return { error: "Provide a YouTube video URL or its 11-character video ID." };
  try {
    let text = timedtextJsonToText(
      await fetchTimedtextJson(`https://www.youtube.com/api/timedtext?v=${id}&lang=en&fmt=json3`)
    );
    if (!text) {
      const listRes = await fetch(
        `https://www.youtube.com/api/timedtext?v=${id}&type=list`,
        { headers: { "User-Agent": "Mozilla/5.0" } }
      );
      const listText = listRes.ok ? await listRes.text() : "";
      const tracks = [];
      for (const m of listText.matchAll(/<track[^>]*baseUrl="([^"]+)"[^>]*lang_code="([^"]+)"/g)) {
        tracks.push({ baseUrl: m[1].replace(/&amp;/g, "&"), lang: m[2] });
      }
      if (!tracks.length) {
        for (const m of listText.matchAll(/<track[^>]*lang_code="([^"]+)"[^>]*baseUrl="([^"]+)"/g)) {
          tracks.push({ baseUrl: m[2].replace(/&amp;/g, "&"), lang: m[1] });
        }
      }
      tracks.sort((a, b) => (a.lang === "en" ? -1 : b.lang === "en" ? 1 : 0));
      for (const track of tracks.slice(0, 3)) {
        const sep = track.baseUrl.includes("?") ? "&" : "?";
        text = timedtextJsonToText(await fetchTimedtextJson(`${track.baseUrl}${sep}fmt=json3`));
        if (text) break;
      }
    }
    if (!text) {
      return { error: "No captions are available for this video, or YouTube blocked the caption request. Try a video with subtitles." };
    }
    return {
      videoId: id,
      url: `https://www.youtube.com/watch?v=${id}`,
      charCount: text.length,
      truncated: text.length > 12000,
      transcript: text.slice(0, 12000)
    };
  } catch (err) {
    return { error: `YouTube transcript fetch failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// SKILL REGISTRY
// ═══════════════════════════════════════════
export const utilitySkills = [
  {
    name: "get_weather",
    description: "Get current weather and forecast for any city",
    category: "weather",
    parameters: { city: "string", lat: "number?", lon: "number?" },
    execute: getWeather
  },
  {
    name: "get_news",
    description: "Get top news headlines by category",
    category: "news",
    parameters: { category: "general|technology|sports|business|entertainment", count: "number?" },
    execute: getNews
  },
  {
    name: "translate",
    description: "Translate text between languages",
    category: "language",
    parameters: { text: "string", from: "string", to: "string" },
    execute: translate
  },
  {
    name: "convert_unit",
    description: "Convert between units (length, weight, temp, speed, data, time)",
    category: "utility",
    parameters: { value: "number", from: "string", to: "string" },
    execute: convertUnit
  },
  {
    name: "define_word",
    description: "Get definition, pronunciation, and examples of a word",
    category: "language",
    parameters: { word: "string" },
    execute: defineWord
  },
  {
    name: "solve_math",
    description: "Solve a math expression step by step",
    category: "math",
    parameters: { expression: "string" },
    execute: solveMath
  },
  {
    name: "find_synonyms",
    description: "Find synonyms for a word",
    category: "language",
    parameters: { word: "string" },
    execute: findSynonyms
  },
  {
    name: "get_ip_info",
    description: "Get current IP address and location info",
    category: "utility",
    parameters: {},
    execute: getIPInfo
  },
  {
    name: "get_joke",
    description: "Get a random joke",
    category: "fun",
    parameters: {},
    execute: getJoke
  },
  {
    name: "get_fact",
    description: "Get a random interesting fact",
    category: "fun",
    parameters: {},
    execute: getFact
  },
  {
    name: "get_stock_price",
    description: "Get live stock/crypto price and daily change for a ticker symbol",
    category: "finance",
    parameters: { symbol: "string" },
    execute: getStockPrice
  },
  {
    name: "get_wikipedia",
    description: "Get the Wikipedia summary for a topic",
    category: "knowledge",
    parameters: { query: "string" },
    execute: getWikipediaSummary
  },
  {
    name: "read_rss",
    description: "Read latest items from any public RSS/Atom feed URL",
    category: "news",
    parameters: { url: "string", count: "number?" },
    execute: readRssFeed
  },
  {
    name: "youtube_transcript",
    description: "Extract captions/transcript text from a YouTube video",
    category: "media",
    parameters: { url: "string", videoId: "string?" },
    execute: getYoutubeTranscript
  },
  {
    name: "convert_currency",
    description: "Convert between currencies with live rates",
    category: "finance",
    parameters: { amount: "number", from: "string", to: "string" },
    execute: convertCurrency
  }
];
