/**
 * J.A.R.V.I.S. — Browser Control Agent
 * User ke browsers ko control karo:
 * - Smart URL resolution (natural language → exact URL)
 * - Open, navigate, search, scroll, find
 * - Browsing history (user account me save)
 * - Bookmarks (user account me save)
 * - Page interaction (click, type, select)
 *
 * Examples:
 * - "NCERT Class 10 Science page 45 kholo" → exact NCERT URL open
 * - "YouTube pe R2H video dikhao" → YouTube search + open
 * - "Gmail kholo" → mail.google.com open
 * - "Wikipedia pe Einstein dhundo" → Wikipedia search
 */

import { getSafetyGuard } from "./safety-guard.mjs";

// ==================== SMART URL RESOLUTION ====================

/**
 * Natural language query ko URL me convert karo
 * "NCERT Class 10 Science page 45" → exact URL
 * Cached for instant repeat queries
 */
const _urlCache = new Map();
const URL_CACHE_MAX = 500;

export async function resolveUrl(query, { userId = null, useSearch = true } = {}) {
  const q = query.toLowerCase().trim();

  // Check cache first (instant for repeats)
  const cacheKey = `${q}|${useSearch}`;
  if (_urlCache.has(cacheKey)) {
    return { ..._urlCache.get(cacheKey), cached: true };
  }

  const result = await _resolveUrlUncached(query, { userId, useSearch });

  // Cache successful resolutions
  if (result.ok) {
    if (_urlCache.size >= URL_CACHE_MAX) {
      // Remove oldest entries
      const firstKey = _urlCache.keys().next().value;
      _urlCache.delete(firstKey);
    }
    _urlCache.set(cacheKey, result);
  }

  return result;
}

async function _resolveUrlUncached(query, { userId = null, useSearch = true } = {}) {
  const q = query.toLowerCase().trim();

  // 1. Direct URL detection
  if (/^https?:\/\//i.test(query)) {
    return { ok: true, url: query, source: "direct", confidence: 1.0 };
  }

  // 2. Known site patterns (synchronous, instant)
  const siteResult = resolveKnownSite(q);
  if (siteResult) return { ...siteResult, source: "known_site" };

  // 3. Book/document patterns (NCERT, etc.)
  const bookResult = resolveBookPage(q);
  if (bookResult) return { ...bookResult, source: "book_pattern" };

  // 4. App patterns
  const appResult = resolveAppUrl(q);
  if (appResult) return { ...appResult, source: "app_pattern" };

  // 5. Search-based resolution (async, cached after first call)
  if (useSearch) {
    try {
      const searchResult = await searchAndResolve(query);
      if (searchResult) return { ...searchResult, source: "search" };
    } catch (err) {
      // Search failed, fall through
    }
  }

  // 6. Fallback: Google search
  return {
    ok: true,
    url: `https://www.google.com/search?q=${encodeURIComponent(query)}`,
    source: "google_fallback",
    confidence: 0.3
  };
}

/**
 * Known websites ka URL pattern
 */
function resolveKnownSite(query) {
  const sites = [
    // Education
    { pattern: /ncert.*class.*10.*science|class.*10.*science.*ncert/, url: "https://ncert.nic.in/textbook.php?jnc1dd=" },
    { pattern: /ncert.*class.*10.*math|class.*10.*math.*ncert/, url: "https://ncert.nic.in/textbook.php?jhm1dd=" },
    { pattern: /ncert.*class.*10.*social|class.*10.*social.*ncert/, url: "https://ncert.nic.in/textbook.php?jsc1dd=" },
    { pattern: /ncert.*class.*12.*physics/, url: "https://ncert.nic.in/textbook.php?jph1dd=" },
    { pattern: /ncert.*class.*12.*chemistry/, url: "https://ncert.nic.in/textbook.php?jch1dd=" },
    { pattern: /ncert.*class.*12.*math/, url: "https://ncert.nic.in/textbook.php?jhs1dd=" },
    { pattern: /khan academy/, url: "https://www.khanacademy.org" },
    { pattern: /byjus/, url: "https://www.byjus.com" },
    { pattern: /unacademy/, url: "https://www.unacademy.com" },

    // Productivity
    { pattern: /gmail|email/, url: "https://mail.google.com" },
    { pattern: /google drive|drive/, url: "https://drive.google.com" },
    { pattern: /google docs|docs/, url: "https://docs.google.com" },
    { pattern: /google sheets|sheets/, url: "https://sheets.google.com" },
    { pattern: /google slides|slides/, url: "https://slides.google.com" },
    { pattern: /google calendar|calendar/, url: "https://calendar.google.com" },
    { pattern: /google photos|photos/, url: "https://photos.google.com" },
    { pattern: /google maps|maps/, url: "https://maps.google.com" },
    { pattern: /google translate|translate/, url: "https://translate.google.com" },
    { pattern: /google classroom|classroom/, url: "https://classroom.google.com" },

    // Social
    { pattern: /youtube/, url: "https://www.youtube.com" },
    { pattern: /twitter|tweet/, url: "https://twitter.com" },
    { pattern: /instagram|insta/, url: "https://www.instagram.com" },
    { pattern: /facebook|fb/, url: "https://www.facebook.com" },
    { pattern: /linkedin/, url: "https://www.linkedin.com" },
    { pattern: /reddit/, url: "https://www.reddit.com" },
    { pattern: /whatsapp web/, url: "https://web.whatsapp.com" },
    { pattern: /telegram web/, url: "https://web.telegram.org" },

    // Knowledge
    { pattern: /wikipedia|wiki/, url: "https://en.wikipedia.org/wiki/Special:Search?search=" },
    { pattern: /stackoverflow/, url: "https://stackoverflow.com" },
    { pattern: /github/, url: "https://github.com" },
    { pattern: /medium/, url: "https://medium.com" },

    // Shopping
    { pattern: /amazon/, url: "https://www.amazon.in" },
    { pattern: /flipkart/, url: "https://www.flipkart.com" },
    { pattern: /myntra/, url: "https://www.myntra.com" },

    // News
    { pattern: /times of india|toi/, url: "https://timesofindia.indiatimes.com" },
    { pattern: /hindustan times|ht/, url: "https://www.hindustantimes.com" },
    { pattern: /ndtv/, url: "https://www.ndtv.com" },
    { pattern: /bbc news|bbc/, url: "https://www.bbc.com/news" },
    { pattern: /cnn/, url: "https://www.cnn.com" },

    // Entertainment
    { pattern: /netflix/, url: "https://www.netflix.com" },
    { pattern: /prime video|amazon prime/, url: "https://www.primevideo.com" },
    { pattern: /hotstar/, url: "https://www.hotstar.com" },
    { pattern: /spotify/, url: "https://open.spotify.com" },

    // Finance
    { pattern: /google pay|gpay/, url: "https://pay.google.com" },
    { pattern: /phonepe/, url: "https://www.phonepe.com" },
    { pattern: /paytm/, url: "https://paytm.com" },
    { pattern: /groww/, url: "https://groww.in" },
    { pattern: /zerodha/, url: "https://kite.zerodha.com" },
  ];

  for (const site of sites) {
    if (site.pattern.test(query)) {
      // Check if query has a search term (e.g., "wikipedia pe Einstein dhundo")
      const searchMatch = query.match(/(?:pe|par|on|me|search|find|khojo|dhundo|search)\s+(.+?)(?:\s+(?:dhundo|khojo|search|find|dikhao|open|kholo|chahiye|chaho))?\s*$/i);
      if (searchMatch && site.url.includes("search")) {
        let searchTerm = searchMatch[1].trim();
        // Remove trailing Hindi action words
        searchTerm = searchTerm.replace(/\s+(dhundo|khojo|search|find|dikhao|open|kholo|chahiye|chaho|pe|par|on|me)$/i, "");
        if (searchTerm) {
          return { ok: true, url: site.url + encodeURIComponent(searchTerm), confidence: 0.9 };
        }
      }
      return { ok: true, url: site.url, confidence: 0.85 };
    }
  }

  return null;
}

/**
 * Book/document page resolution
 * "NCERT Class 10 Science page 45" → exact chapter URL
 */
function resolveBookPage(query) {
  const q = query.toLowerCase();

  // NCERT pattern
  const ncertMatch = q.match(/ncert.*class.*(\d+).*?(science|math|mathematics|social|physics|chemistry|biology|english|hindi)/);
  if (ncertMatch) {
    const classNum = ncertMatch[1];
    const subject = ncertMatch[2];
    const pageMatch = query.match(/page\s*(\d+)/i);
    const page = pageMatch ? pageMatch[1] : null;

    // NCERT textbook IDs (common ones)
    const ncertIds = {
      "10-science": "jnc1dd",
      "10-math": "jhm1dd",
      "10-mathematics": "jhm1dd",
      "10-social": "jsc1dd",
      "10-english": "jle1dd",
      "10-hindi": "jhi1dd",
      "12-physics": "jph1dd",
      "12-chemistry": "jch1dd",
      "12-math": "jhs1dd",
      "12-mathematics": "jhs1dd",
      "12-biology": "jbi1dd",
      "12-english": "jle1dd",
      "12-hindi": "jhi1dd",
    };

    const key = `${classNum}-${subject}`;
    const ncertId = ncertIds[key];

    if (ncertId) {
      let url = `https://ncert.nic.in/textbook.php?${ncertId}=`;
      if (page) {
        // NCERT doesn't have direct page URLs, but we can construct a search
        url = `https://ncert.nic.in/textbook.php?${ncertId}=&page=${page}`;
      }
      return { ok: true, url, confidence: 0.9, note: page ? `Page ${page}` : "Full textbook" };
    }
  }

  // PDF pattern
  const pdfMatch = query.match(/(\w+[\w\s]*?)\s*(?:book|pdf|textbook)\s*(?:class\s*)?(\d+)?/i);
  if (pdfMatch && query.includes("pdf")) {
    const bookName = pdfMatch[1].trim();
    const classNum = pdfMatch[2] || "";
    const searchQuery = `${bookName} class ${classNum} pdf download`;
    return {
      ok: true,
      url: `https://www.google.com/search?q=${encodeURIComponent(searchQuery)}`,
      confidence: 0.6,
      note: "PDF search"
    };
  }

  return null;
}

/**
 * App URL patterns
 */
function resolveAppUrl(query) {
  const apps = [
    { pattern: /whatsapp/, url: "https://web.whatsapp.com" },
    { pattern: /telegram/, url: "https://web.telegram.org" },
    { pattern: /discord/, url: "https://discord.com/app" },
    { pattern: /slack/, url: "https://slack.com" },
    { pattern: /zoom/, url: "https://zoom.us" },
    { pattern: /teams/, url: "https://teams.microsoft.com" },
    { pattern: /notion/, url: "https://www.notion.so" },
    { pattern: /canva/, url: "https://www.canva.com" },
    { pattern: /figma/, url: "https://www.figma.com" },
    { pattern: /miro/, url: "https://miro.com" },
    { pattern: /trello/, url: "https://trello.com" },
    { pattern: /asana/, url: "https://app.asana.com" },
    { pattern: /jira/, url: "https://www.atlassian.com/software/jira" },
    { pattern: /chatgpt|openai/, url: "https://chat.openai.com" },
    { pattern: /claude/, url: "https://claude.ai" },
    { pattern: /gemini|bard/, url: "https://gemini.google.com" },
    { pattern: /perplexity/, url: "https://www.perplexity.ai" },
    { pattern: /midjourney/, url: "https://www.midjourney.com" },
    { pattern: /deepseek/, url: "https://chat.deepseek.com" },
    { pattern: /hugging face|huggingface/, url: "https://huggingface.co" },
  ];

  for (const app of apps) {
    if (app.pattern.test(query)) {
      return { ok: true, url: app.url, confidence: 0.85 };
    }
  }

  return null;
}

/**
 * Web search se URL resolve karo
 */
async function searchAndResolve(query) {
  try {
    const searchUrl = `https://api.duckduckgo.com/?q=${encodeURIComponent(query)}&format=json&no_html=1&skip_disambig=1`;
    const res = await fetch(searchUrl, { signal: AbortSignal.timeout(3000) });
    const data = await res.json();

    // Check AbstractURL
    if (data.AbstractURL) {
      return { ok: true, url: data.AbstractURL, confidence: 0.8 };
    }

    // Check related topics
    if (data.RelatedTopics && data.RelatedTopics.length > 0) {
      for (const topic of data.RelatedTopics) {
        if (topic.FirstURL) {
          return { ok: true, url: topic.FirstURL, confidence: 0.6 };
        }
      }
    }

    return null;
  } catch {
    return null;
  }
}

// ==================== BROWSER CONTROL ====================

/**
 * URL browser me open karo (phone pe)
 */
export async function openInBrowser(store, url, { userId = null, deviceId = "auto", source = "user" } = {}) {
  try {
    // Save to history if userId provided
    if (userId) {
      await saveToHistory(store, userId, { url, action: "open", timestamp: new Date().toISOString() });
    }

    // Execute via dispatchCommand
    const { dispatchCommand } = await import("../engine.mjs");
    const result = await dispatchCommand(store, {
      prompt: `Open ${url} in browser`,
      deviceId,
      source,
      skipApproval: false
    });

    return {
      ok: true,
      url,
      result: result.summary || "Opened in browser",
      commandId: result.commandId
    };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

/**
 * Search karo aur best result open karo
 */
export async function searchAndOpen(store, query, { userId = null, deviceId = "auto", source = "user" } = {}) {
  try {
    // First resolve URL
    const resolved = await resolveUrl(query, { userId });

    // Open in browser
    const openResult = await openInBrowser(store, resolved.url, { userId, deviceId, source });

    return {
      ...openResult,
      resolved,
      query
    };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

/**
 * Page pe text find karo
 */
export async function findOnPage(store, text, { deviceId = "auto", source = "user" } = {}) {
  try {
    const { dispatchCommand } = await import("../engine.mjs");
    const result = await dispatchCommand(store, {
      prompt: `Find "${text}" on current page`,
      deviceId,
      source,
      skipApproval: false
    });

    return { ok: true, text, result: result.summary || "Searching..." };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

/**
 * Page scroll karo
 */
export async function scrollPage(store, direction = "down", { deviceId = "auto", source = "user" } = {}) {
  try {
    const { dispatchCommand } = await import("../engine.mjs");
    const result = await dispatchCommand(store, {
      prompt: `Scroll ${direction}`,
      deviceId,
      source,
      skipApproval: false
    });

    return { ok: true, direction, result: result.summary || "Scrolled" };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

/**
 * Browser back/forward
 */
export async function browserNavigate(store, action, { deviceId = "auto", source = "user" } = {}) {
  try {
    const { dispatchCommand } = await import("../engine.mjs");
    const prompt = action === "back" ? "Go back in browser" : "Go forward in browser";
    const result = await dispatchCommand(store, { prompt, deviceId, source, skipApproval: false });

    return { ok: true, action, result: result.summary || "Navigated" };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

/**
 * Multiple tabs management
 */
export async function manageTabs(store, action, { url = null, deviceId = "auto", source = "user" } = {}) {
  try {
    const { dispatchCommand } = await import("../engine.mjs");
    let prompt;

    switch (action) {
      case "new":
        prompt = url ? `Open new tab with ${url}` : "Open new browser tab";
        break;
      case "close":
        prompt = "Close current browser tab";
        break;
      case "switch":
        prompt = "Switch to next browser tab";
        break;
      case "list":
        return { ok: true, tabs: "Tab listing requires device screenshot" };
      default:
        return { ok: false, error: `Unknown action: ${action}` };
    }

    const result = await dispatchCommand(store, { prompt, deviceId, source, skipApproval: false });
    return { ok: true, action, result: result.summary || "Done" };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

// ==================== HISTORY & BOOKMARKS (ACCOUNT) ====================

/**
 * Browsing history save karo (user account me)
 */
export async function saveToHistory(store, userId, entry) {
  try {
    // Save to store (Supabase or local)
    const historyKey = `browser_history_${userId}`;
    const history = (await store.get(historyKey)) || [];
    history.unshift(entry);

    // Keep last 500 entries
    if (history.length > 500) history.length = 500;

    await store.set(historyKey, history);
    return { ok: true, count: history.length };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

/**
 * Browsing history nikalo (user account se)
 */
export async function getHistory(store, userId, { limit = 50, offset = 0 } = {}) {
  try {
    const historyKey = `browser_history_${userId}`;
    const history = (await store.get(historyKey)) || [];
    return { ok: true, history: history.slice(offset, offset + limit), total: history.length };
  } catch (err) {
    return { ok: false, error: err.message, history: [] };
  }
}

/**
 * Bookmark save karo (user account me)
 */
export async function addBookmark(store, userId, { url, title = "", tags = [] }) {
  try {
    const bookmarksKey = `browser_bookmarks_${userId}`;
    const bookmarks = (await store.get(bookmarksKey)) || [];

    // Check duplicate
    if (bookmarks.some(b => b.url === url)) {
      return { ok: true, message: "Already bookmarked" };
    }

    bookmarks.unshift({ url, title, tags, addedAt: new Date().toISOString() });
    await store.set(bookmarksKey, bookmarks);
    return { ok: true, bookmarks };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

/**
 * Bookmarks nikalo (user account se)
 */
export async function getBookmarks(store, userId) {
  try {
    const bookmarksKey = `browser_bookmarks_${userId}`;
    const bookmarks = (await store.get(bookmarksKey)) || [];
    return { ok: true, bookmarks };
  } catch (err) {
    return { ok: false, error: err.message, bookmarks: [] };
  }
}

/**
 * Bookmark remove karo
 */
export async function removeBookmark(store, userId, url) {
  try {
    const bookmarksKey = `browser_bookmarks_${userId}`;
    let bookmarks = (await store.get(bookmarksKey)) || [];
    bookmarks = bookmarks.filter(b => b.url !== url);
    await store.set(bookmarksKey, bookmarks);
    return { ok: true, bookmarks };
  } catch (err) {
    return { ok: false, error: err.message };
  }
}

/**
 * Search history se dhundo
 */
export async function searchHistory(store, userId, query) {
  try {
    const historyKey = `browser_history_${userId}`;
    const history = (await store.get(historyKey)) || [];
    const q = query.toLowerCase();
    const results = history.filter(h =>
      h.url.toLowerCase().includes(q) ||
      (h.title && h.title.toLowerCase().includes(q))
    );
    return { ok: true, results: results.slice(0, 20) };
  } catch (err) {
    return { ok: false, error: err.message, results: [] };
  }
}

// ==================== TOOL SCHEMAS ====================

export const BROWSER_TOOLS = [
  {
    name: "resolve_url",
    description: "Convert natural language to a URL. E.g., 'NCERT Class 10 Science page 45' → exact URL.",
    parameters: {
      type: "object",
      properties: {
        query: { type: "string", description: "Natural language description of what to open" }
      },
      required: ["query"]
    }
  },
  {
    name: "open_url",
    description: "Open a URL in the browser on the user's phone.",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to open" }
      },
      required: ["url"]
    }
  },
  {
    name: "search_and_open",
    description: "Search for something and open the best result in browser.",
    parameters: {
      type: "object",
      properties: {
        query: { type: "string", description: "What to search for" }
      },
      required: ["query"]
    }
  },
  {
    name: "find_on_page",
    description: "Find specific text on the current page.",
    parameters: {
      type: "object",
      properties: {
        text: { type: "string", description: "Text to find" }
      },
      required: ["text"]
    }
  },
  {
    name: "scroll_page",
    description: "Scroll the current page up or down.",
    parameters: {
      type: "object",
      properties: {
        direction: { type: "string", enum: ["up", "down", "top", "bottom"], description: "Scroll direction" }
      },
      required: ["direction"]
    }
  },
  {
    name: "browser_back",
    description: "Go back in browser history.",
    parameters: { type: "object", properties: {} }
  },
  {
    name: "browser_forward",
    description: "Go forward in browser history.",
    parameters: { type: "object", properties: {} }
  },
  {
    name: "add_bookmark",
    description: "Bookmark the current page.",
    parameters: {
      type: "object",
      properties: {
        title: { type: "string", description: "Bookmark title" },
        url: { type: "string", description: "URL to bookmark" }
      },
      required: ["url"]
    }
  },
  {
    name: "get_bookmarks",
    description: "Get all saved bookmarks.",
    parameters: { type: "object", properties: {} }
  },
  {
    name: "get_history",
    description: "Get browsing history.",
    parameters: {
      type: "object",
      properties: {
        limit: { type: "number", description: "Number of entries (default 20)" }
      }
    }
  },
  {
    name: "new_tab",
    description: "Open a new browser tab.",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to open in new tab (optional)" }
      }
    }
  },
  {
    name: "close_tab",
    description: "Close the current browser tab.",
    parameters: { type: "object", properties: {} }
  }
];

/**
 * Run browser tool
 */
export async function runBrowserTool(store, toolName, args, context = {}) {
  const { userId = null, deviceId = "auto", source = "user" } = context;

  switch (toolName) {
    case "resolve_url":
      return resolveUrl(args.query, { userId });

    case "open_url":
      return openInBrowser(store, args.url, { userId, deviceId, source });

    case "search_and_open":
      return searchAndOpen(store, args.query, { userId, deviceId, source });

    case "find_on_page":
      return findOnPage(store, args.text, { deviceId, source });

    case "scroll_page":
      return scrollPage(store, args.direction || "down", { deviceId, source });

    case "browser_back":
      return browserNavigate(store, "back", { deviceId, source });

    case "browser_forward":
      return browserNavigate(store, "forward", { deviceId, source });

    case "add_bookmark":
      if (!userId) return { ok: false, error: "Login required for bookmarks" };
      return addBookmark(store, userId, { url: args.url, title: args.title || "" });

    case "get_bookmarks":
      if (!userId) return { ok: false, error: "Login required" };
      return getBookmarks(store, userId);

    case "get_history":
      if (!userId) return { ok: false, error: "Login required" };
      return getHistory(store, userId, { limit: args.limit || 20 });

    case "new_tab":
      return manageTabs(store, "new", { url: args.url, deviceId, source });

    case "close_tab":
      return manageTabs(store, "close", { deviceId, source });

    default:
      return { ok: false, error: `Unknown browser tool: ${toolName}` };
  }
}
