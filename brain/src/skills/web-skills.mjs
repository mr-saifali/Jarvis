/**
 * MARCUS — Web Skills
 * Search, Read Pages, Summarize, Monitor, Archive, etc.
 * Sab free APIs use karte hain
 */
import { fetchPublic, PublicFetchError } from "../security/public-fetch.mjs";
import { obscuraFetch, obscuraStatus } from "./obscura.mjs";

// ═══════════════════════════════════════════
// WEB SEARCH (DuckDuckGo — free, no key)
// ═══════════════════════════════════════════
function decodeHtmlEntities(text) {
  return String(text || "")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n) || 0))
    .replace(/<[^>]+>/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function parseDuckDuckGoHtml(html, count) {
  const anchors = [...html.matchAll(/<a[^>]+class="result__a"[^>]+href="([^"]+)"[^>]*>([\s\S]*?)<\/a>/gi)];
  const snippets = [...html.matchAll(/<a[^>]+class="result__snippet"[^>]*>([\s\S]*?)<\/a>/gi)];
  const results = [];
  anchors.slice(0, count).forEach((m, index) => {
    let url = m[1].replace(/&amp;/g, "&");
    const uddg = url.match(/[?&]uddg=([^&]+)/);
    if (uddg) {
      try { url = decodeURIComponent(uddg[1]); } catch { /* keep raw url */ }
    } else if (url.startsWith("//")) {
      url = `https:${url}`;
    }
    const title = decodeHtmlEntities(m[2]);
    const text = snippets[index] ? decodeHtmlEntities(snippets[index][1]) : "";
    if (title && url.startsWith("http")) results.push({ type: "result", title, text, url });
  });
  return results;
}

async function duckDuckGoHtmlSearch(query, count) {
  const res = await fetch(
    `https://html.duckduckgo.com/html/?q=${encodeURIComponent(query)}`,
    { headers: { "User-Agent": "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36" } }
  );
  if (!res.ok) return [];
  return parseDuckDuckGoHtml(await res.text(), count);
}

export async function webSearch({ query, count = 5, env = process.env }) {
  // Fast path: Obscura engine fetches the search SERP if configured locally.
  if (obscuraStatus(env).enabled) {
    const r = await obscuraFetch(`https://html.duckduckgo.com/html/?q=${encodeURIComponent(query)}`, { env });
    if (r.ok) {
      const htmlResults = parseDuckDuckGoHtml(r.text, count);
      if (htmlResults.length) {
        return {
          query,
          count: htmlResults.length,
          results: htmlResults,
          answer: htmlResults[0]?.text || null,
          source: "obscura-duckduckgo-html",
          engine: r.engine,
          ms: r.ms
        };
      }
    }
    // fall through to normal DuckDuckGo path
  }
  try {
    const htmlResults = await duckDuckGoHtmlSearch(query, count);
    if (htmlResults.length) {
      return {
        query,
        count: htmlResults.length,
        results: htmlResults,
        answer: htmlResults[0]?.text || null,
        source: "duckduckgo-html"
      };
    }
  } catch {
    // fall through to Instant Answer below
  }
  try {
    // DuckDuckGo Instant Answer API (fallback)
    const res = await fetch(
      `https://api.duckduckgo.com/?q=${encodeURIComponent(query)}&format=json&no_html=1&skip_disambig=1`
    );
    const data = await res.json();

    const results = [];

    // Abstract (direct answer)
    if (data.AbstractText) {
      results.push({
        type: "answer",
        title: data.Heading || query,
        text: data.AbstractText,
        source: data.AbstractSource,
        url: data.AbstractURL
      });
    }

    // Related topics
    if (data.RelatedTopics) {
      for (const topic of data.RelatedTopics.slice(0, count)) {
        if (topic.Text) {
          results.push({
            type: "topic",
            title: topic.Text.split(" - ")[0],
            text: topic.Text,
            url: topic.FirstURL
          });
        }
      }
    }

    // Definition
    if (data.Definition) {
      results.push({
        type: "definition",
        text: data.Definition,
        source: data.DefinitionSource,
        url: data.DefinitionURL
      });
    }

    return {
      query,
      count: results.length,
      results,
      answer: data.AbstractText || null,
      source: "duckduckgo-instant"
    };
  } catch (err) {
    return { error: `Search failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// WEB PAGE READER — Read & extract content
// ═══════════════════════════════════════════
function parseWebPageHtml(url, html, textLimit, finalUrl = url) {
  // Script/style content is data, never instructions for the agent.
  let text = html
    .replace(/<script[^>]*>[\s\S]*?<\/script>/gi, "")
    .replace(/<style[^>]*>[\s\S]*?<\/style>/gi, "")
    .replace(/<nav[^>]*>[\s\S]*?<\/nav>/gi, "")
    .replace(/<footer[^>]*>[\s\S]*?<\/footer>/gi, "")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/\s+/g, " ")
    .trim();

  const titleMatch = html.match(/<title[^>]*>([^<]+)<\/title>/i);
  const title = titleMatch ? titleMatch[1].trim() : "Untitled";
  const descMatch = html.match(/<meta[^>]*name=["']description["'][^>]*content=["']([^"']+)["']/i);
  const description = descMatch ? descMatch[1] : null;
  if (text.length > textLimit) text = text.substring(0, textLimit) + "... [truncated]";

  const links = [];
  const linkRegex = /<a[^>]*href=["'](https?:\/\/[^"']+)["'][^>]*>([^<]+)<\/a>/gi;
  let linkMatch;
  while ((linkMatch = linkRegex.exec(html)) && links.length < 20) {
    links.push({ url: linkMatch[1], text: linkMatch[2].trim() });
  }

  return {
    url,
    finalUrl,
    title,
    description,
    content: text,
    word_count: text.split(/\s+/).filter(Boolean).length,
    links: links.slice(0, 10)
  };
}

export async function readWebPage({ url, maxLength = 5000, fetchImpl = fetchPublic, timeoutMs = 10_000, env = process.env }) {
  const textLimit = Math.max(1, Math.min(20_000, Number.isFinite(Number(maxLength)) ? Math.floor(Number(maxLength)) : 5000));
  // Fast path: Obscura engine for agent page reads; falls back to fetchPublic.
  if (obscuraStatus(env).enabled) {
    const r = await obscuraFetch(url, { env });
    if (r.ok) return { ...parseWebPageHtml(url, r.text, textLimit), engine: r.engine, ms: r.ms };
  }
  try {
    const res = await fetchImpl(url, {
      timeoutMs,
      maxBytes: Math.min(2_000_000, Math.max(100_000, textLimit * 20)),
      headers: {
        "User-Agent": "Mozilla/5.0 (compatible; JarvisBot/1.0)",
        Accept: "text/html,application/xhtml+xml"
      }
    });
    if (!res.ok) return { error: `Failed to read page: HTTP ${res.status}`, status: res.status };
    const html = await res.text();
    return parseWebPageHtml(url, html, textLimit, res.finalUrl || res.url || url);
  } catch (err) {
    return {
      error: err instanceof PublicFetchError
        ? `Failed to read page: ${err.message}`
        : "Failed to read page: the request could not be completed."
    };
  }
}

// ═══════════════════════════════════════════
// SUMMARIZE — AI-powered text summarization
// ═══════════════════════════════════════════
export async function summarizeText({ text, length = "medium", language = "auto" }) {
  try {
    const { llmJSON, llmConfig } = await import("../llm/index.mjs");
    const config = llmConfig();
    if (!config.enabled) {
      // Fallback: simple extractive summary
      return fallbackSummarize(text, length);
    }

    const maxLength = { short: 100, medium: 250, long: 500 }[length] || 250;

    const result = await llmJSON({
      task: "extract",
      route: "skills",
      messages: [{
        role: "user",
        content: `Summarize the following text in ${maxLength} words. ${language !== "auto" ? `Respond in ${language}.` : ""}\n\n${text.substring(0, 8000)}`
      }],
      temperature: 0.3
    });

    const data = result.data || {};
    const summary = typeof data.summary === "string"
      ? data.summary
      : typeof data.text === "string" ? data.text : "";
    return {
      original_length: text.length,
      summary: summary || fallbackSummarize(text, length).summary,
      summary_length: length,
      compression_ratio: `${((summary.length / Math.max(1, text.length)) * 100).toFixed(1)}%`
    };
  } catch (err) {
    return fallbackSummarize(text, length);
  }
}

function fallbackSummarize(text, length) {
  const sentences = text.match(/[^.!?]+[.!?]+/g) || [text];
  const maxSentences = { short: 2, medium: 4, long: 7 }[length] || 4;

  // Score sentences by word frequency
  const words = text.toLowerCase().split(/\W+/);
  const freq = {};
  for (const w of words) { if (w.length > 3) freq[w] = (freq[w] || 0) + 1; }

  const scored = sentences.map((s, i) => {
    const sWords = s.toLowerCase().split(/\W+/);
    const score = sWords.reduce((sum, w) => sum + (freq[w] || 0), 0) / (sWords.length || 1);
    return { index: i, sentence: s.trim(), score };
  });

  scored.sort((a, b) => b.score - a.score);
  const top = scored.slice(0, maxSentences).sort((a, b) => a.index - b.index);

  return {
    original_length: text.length,
    summary: top.map(s => s.sentence).join(" "),
    summary_length: length,
    method: "extractive"
  };
}

// ═══════════════════════════════════════════
// URL SHORTENER (free)
// ═══════════════════════════════════════════
export async function shortenUrl({ url }) {
  try {
    const res = await fetch(`https://tinyurl.com/api-create.php?url=${encodeURIComponent(url)}`);
    const shortUrl = await res.text();
    if (shortUrl.startsWith("http")) {
      return { original: url, shortened: shortUrl };
    }
    return { error: "Shortening failed" };
  } catch (err) {
    return { error: `URL shorten failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// IP GEOLOCATION
// ═══════════════════════════════════════════
export async function lookupIP({ ip }) {
  try {
    const res = await fetch(`https://ipapi.co/${ip || ""}/json/`);
    const data = await res.json();
    if (data.error) return { error: data.reason || "IP lookup failed" };
    return {
      ip: data.ip,
      city: data.city,
      region: data.region,
      country: data.country_name,
      latitude: data.latitude,
      longitude: data.longitude,
      isp: data.org,
      timezone: data.timezone,
      currency: data.currency,
      calling_code: data.country_calling_code
    };
  } catch (err) {
    return { error: `IP lookup failed: ${err.message}` };
  }
}

// ═══════════════════════════════════════════
// PASSWORD STRENGTH CHECKER
// ═══════════════════════════════════════════
export function checkPasswordStrength({ password }) {
  let score = 0;
  const feedback = [];

  if (password.length >= 8) score += 1; else feedback.push("Use at least 8 characters");
  if (password.length >= 12) score += 1;
  if (password.length >= 16) score += 1;
  if (/[a-z]/.test(password)) score += 1; else feedback.push("Add lowercase letters");
  if (/[A-Z]/.test(password)) score += 1; else feedback.push("Add uppercase letters");
  if (/[0-9]/.test(password)) score += 1; else feedback.push("Add numbers");
  if (/[^a-zA-Z0-9]/.test(password)) score += 1; else feedback.push("Add special characters");

  // Check for common patterns
  if (/123456|password|qwerty|letmein|admin/i.test(password)) {
    score = Math.min(score, 2);
    feedback.push("⚠️ Avoid common passwords");
  }

  const levels = ["Very Weak", "Weak", "Fair", "Good", "Strong", "Very Strong", "Excellent"];
  const level = levels[Math.min(score, levels.length - 1)];

  return {
    score,
    max_score: 7,
    level,
    strength_bar: "█".repeat(score) + "░".repeat(7 - score),
    feedback: feedback.length ? feedback : ["✅ Great password!"],
    estimated_crack_time: estimateCrackTime(score, password.length)
  };
}

function estimateCrackTime(score, length) {
  const times = ["instant", "instant", "seconds", "hours", "days", "years", "centuries"];
  return times[Math.min(score, times.length - 1)];
}

// ═══════════════════════════════════════════
// TEXT ANALYTICS
// ═══════════════════════════════════════════
export function analyzeText({ text }) {
  const words = text.split(/\s+/).filter(w => w.length > 0);
  const sentences = text.match(/[^.!?]+[.!?]+/g) || [text];
  const paragraphs = text.split(/\n\n+/).filter(p => p.trim().length > 0);

  // Word frequency
  const freq = {};
  const stopWords = new Set(["the","a","an","is","are","was","were","be","been","being","have","has","had","do","does","did","will","would","could","should","may","might","shall","can","need","dare","ought","used","to","of","in","for","on","with","at","by","from","as","into","through","during","before","after","above","below","between","out","off","over","under","again","further","then","once","here","there","when","where","why","how","all","both","each","few","more","most","other","some","such","no","nor","not","only","own","same","so","than","too","very","just","because","but","and","or","if","while","that","this","these","those","i","me","my","we","our","you","your","he","him","his","she","her","it","its","they","them","their","what","which","who","whom"]);

  for (const w of words) {
    const lower = w.toLowerCase().replace(/[^a-z]/g, "");
    if (lower.length > 2 && !stopWords.has(lower)) {
      freq[lower] = (freq[lower] || 0) + 1;
    }
  }

  const topWords = Object.entries(freq)
    .sort((a, b) => b[1] - a[1])
    .slice(0, 15)
    .map(([word, count]) => ({ word, count }));

  // Readability (Flesch-Kincaid approximation)
  const avgWordsPerSentence = words.length / sentences.length;
  const avgSyllables = words.reduce((sum, w) => sum + countSyllables(w), 0) / words.length;
  const readability = 206.835 - (1.015 * avgWordsPerSentence) - (84.6 * avgSyllables);

  return {
    word_count: words.length,
    sentence_count: sentences.length,
    paragraph_count: paragraphs.length,
    avg_words_per_sentence: avgWordsPerSentence.toFixed(1),
    avg_word_length: (words.reduce((s, w) => s + w.length, 0) / words.length).toFixed(1),
    readability_score: readability.toFixed(1),
    readability_level: readability > 80 ? "Easy" : readability > 60 ? "Standard" : readability > 40 ? "Difficult" : "Very Difficult",
    top_words: topWords,
    characters: text.length,
    unique_words: Object.keys(freq).length
  };
}

function countSyllables(word) {
  word = word.toLowerCase().replace(/[^a-z]/g, "");
  if (word.length <= 3) return 1;
  word = word.replace(/(?:[^laeiouy]es|ed|[^laeiouy]e)$/, "");
  word = word.replace(/^y/, "");
  const matches = word.match(/[aeiouy]{1,2}/g);
  return matches ? matches.length : 1;
}

// ═══════════════════════════════════════════
// COLOR PALETTE GENERATOR
// ═══════════════════════════════════════════
export function generatePalette({ baseColor = "#22d3ee", count = 5 }) {
  // Convert hex to HSL
  const hexToHsl = (hex) => {
    const r = parseInt(hex.slice(1, 3), 16) / 255;
    const g = parseInt(hex.slice(3, 5), 16) / 255;
    const b = parseInt(hex.slice(5, 7), 16) / 255;
    const max = Math.max(r, g, b), min = Math.min(r, g, b);
    let h, s, l = (max + min) / 2;
    if (max === min) { h = s = 0; }
    else {
      const d = max - min;
      s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
      switch (max) {
        case r: h = ((g - b) / d + (g < b ? 6 : 0)) / 6; break;
        case g: h = ((b - r) / d + 2) / 6; break;
        case b: h = ((r - g) / d + 4) / 6; break;
      }
    }
    return { h: h * 360, s: s * 100, l: l * 100 };
  };

  const { h, s, l } = hexToHsl(baseColor);
  const palette = [];

  for (let i = 0; i < count; i++) {
    const newH = (h + (i * 360 / count)) % 360;
    const newS = Math.max(20, Math.min(90, s + (i % 2 === 0 ? 10 : -10)));
    const newL = Math.max(20, Math.min(80, l + (i - Math.floor(count / 2)) * 8));

    // Convert HSL to hex
    const c = (1 - Math.abs(2 * newL / 100 - 1)) * newS / 100;
    const x = c * (1 - Math.abs((newH / 60) % 2 - 1));
    const m = newL / 100 - c / 2;
    let r, g, b;
    if (newH < 60) [r, g, b] = [c, x, 0];
    else if (newH < 120) [r, g, b] = [x, c, 0];
    else if (newH < 180) [r, g, b] = [0, c, x];
    else if (newH < 240) [r, g, b] = [0, x, c];
    else if (newH < 300) [r, g, b] = [x, 0, c];
    else [r, g, b] = [c, 0, x];

    const toHex = (v) => Math.round((v + m) * 255).toString(16).padStart(2, "0");
    palette.push(`#${toHex(r)}${toHex(g)}${toHex(b)}`);
  }

  return {
    base: baseColor,
    palette,
    colors: palette.map((hex, i) => ({
      hex,
      name: ["Primary", "Secondary", "Accent", "Background", "Surface", "Text", "Muted"][i] || `Color ${i + 1}`
    }))
  };
}

// ═══════════════════════════════════════════
// SKILL REGISTRY
// ═══════════════════════════════════════════
export const webSkills = [
  {
    name: "web_search",
    description: "Search the web for any query",
    category: "search",
    execute: webSearch
  },
  {
    name: "read_page",
    description: "Read and extract content from a web page",
    category: "research",
    execute: readWebPage
  },
  {
    name: "summarize",
    description: "Summarize any text (short, medium, long)",
    category: "ai",
    execute: summarizeText
  },
  {
    name: "shorten_url",
    description: "Shorten a long URL",
    category: "utility",
    execute: shortenUrl
  },
  {
    name: "lookup_ip",
    description: "Look up IP address details",
    category: "network",
    execute: lookupIP
  },
  {
    name: "check_password",
    description: "Check password strength",
    category: "security",
    execute: checkPasswordStrength
  },
  {
    name: "analyze_text",
    description: "Analyze text: word count, readability, top words",
    category: "analytics",
    execute: analyzeText
  },
  {
    name: "generate_palette",
    description: "Generate color palette from base color",
    category: "design",
    execute: generatePalette
  }
];
