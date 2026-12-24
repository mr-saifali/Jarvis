/**
 * Shared URL / Hinglish resolver for the desktop browser.
 * Mirrors android/.../JarvisBrowserResolver.kt so voice and typed commands
 * behave the same on every platform.
 */
(function (root) {
  "use strict";

  const HOME_URL = "https://www.google.com";
  const KNOWN_SITES = [
    ["youtube", "https://www.youtube.com"],
    ["gmail", "https://mail.google.com"],
    ["google drive", "https://drive.google.com"],
    ["google docs", "https://docs.google.com"],
    ["google maps", "https://maps.google.com"],
    ["google translate", "https://translate.google.com"],
    ["google classroom", "https://classroom.google.com"],
    ["google news", "https://news.google.com"],
    ["wikipedia", "https://en.wikipedia.org"],
    ["spotify", "https://open.spotify.com"],
    ["github", "https://github.com"],
    ["notion", "https://www.notion.so"],
    ["whatsapp", "https://web.whatsapp.com"],
    ["telegram", "https://web.telegram.org"],
    ["instagram", "https://www.instagram.com"],
    ["facebook", "https://www.facebook.com"],
    ["x.com", "https://x.com"],
    ["twitter", "https://x.com"],
    ["reddit", "https://www.reddit.com"],
    ["amazon", "https://www.amazon.in"],
    ["flipkart", "https://www.flipkart.com"],
    ["irctc", "https://www.irctc.co.in"],
    ["khan academy", "https://www.khanacademy.org"],
    ["ncert", "https://ncert.nic.in"],
    ["chatgpt", "https://chat.openai.com"],
    ["gemini", "https://gemini.google.com"],
    ["claude", "https://claude.ai"],
    ["perplexity", "https://www.perplexity.ai"]
  ];
  const ENGINE_PATTERNS = [
    [/\byoutube\b|\byt\b/i, "https://www.youtube.com/results?search_query=%s"],
    [/wikipedia|\bwiki\b/i, "https://en.wikipedia.org/wiki/Special:Search?search=%s"],
    [/google|search|dhund|khoj/i, "https://www.google.com/search?q=%s"],
    [/maps|navigation/i, "https://www.google.com/maps/search/?api=1&query=%s"],
    [/news|khabar|samachar/i, "https://news.google.com/search?q=%s"],
    [/amazon/i, "https://www.amazon.in/s?k=%s"],
    [/flipkart/i, "https://www.flipkart.com/search?q=%s"]
  ];
  const CHROME = /^\s*(?:hey\s+)?(?:jarvis|marcus)?\s*(?:browser\s+)?(?:me|mein|pe|par|in|se|ko|to)?\s*/i;
  const LEADING_VERB = /^\s*(?:please\s+)?(?:open|kholo|khol|launch|go\s+to|visit|browse\s+to)\s+/i;
  const TRAILING_VERB = /(?:^|\s)(?:kholo|khol|open|launch|chalu|karo|kar|do|dikhao|dekho|dhundo|dhoondho|search\s*karo|search)\s*[.!?]*$/i;
  const DOMAIN = /^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+(?::\d{1,5})?(?:\/[^\s]*)?$/i;
  const SCHEME = /^([a-z][a-z0-9+.-]*):/i;

  function knownSite(text) {
    const lower = text.replace(TRAILING_VERB, "").trim().toLowerCase().replace(CHROME, "").replace(/^www\./, "").trim();
    const hit = KNOWN_SITES.find(([name]) => lower === name || lower === name + ".com" || lower.startsWith(name + "."));
    return hit ? hit[1] : null;
  }

  function search(query) {
    return "https://www.google.com/search?q=" + encodeURIComponent(query);
  }

  function resolve(input) {
    let text = String(input || "").trim().replace(/\u00a0/g, " ");
    if (!text) return HOME_URL;
    text = text.replace(LEADING_VERB, "").trim();
    if (!text) return HOME_URL;

    const scheme = text.match(SCHEME);
    if (scheme) {
      const name = scheme[1].toLowerCase();
      if (name === "https") return text;
      if (name === "http") return "https://" + text.slice(text.indexOf("://") + 3);
      return search(text); // blocks javascript:, file:, data:, intent:
    }
    if (DOMAIN.test(text)) return "https://" + text;

    const onSite = text.match(/^(.+?)\s+(?:pe|par|on|in)\s+(.+)$/i);
    if (onSite) {
      const site = onSite[1].trim();
      const query = onSite[2].trim().replace(TRAILING_VERB, "").trim();
      if (query) {
        for (const [pattern, template] of ENGINE_PATTERNS) {
          if (pattern.test(site)) return template.replace("%s", encodeURIComponent(query));
        }
        const home = knownSite(site);
        if (home) return home + "/search?q=" + encodeURIComponent(query);
      }
    }

    for (const [pattern, template] of ENGINE_PATTERNS) {
      if (pattern.test(text)) {
        const query = text.replace(pattern, "").replace(TRAILING_VERB, "")
          .replace(CHROME, "").replace(/^[\s,:\-—]+/, "").replace(/^(?:pe|par|on|me)\s+/i, "").trim();
        if (query) return template.replace("%s", encodeURIComponent(query));
      }
    }
    const home = knownSite(text);
    if (home) return home;
    return search(text.replace(TRAILING_VERB, "").replace(CHROME, "").trim() || text);
  }

  function isUrlLike(input) {
    const text = String(input || "").trim();
    if (!text) return true;
    const rest = text.replace(LEADING_VERB, "").trim();
    return SCHEME.test(text) || DOMAIN.test(text) || SCHEME.test(rest) || DOMAIN.test(rest);
  }

  function displayHost(url) {
    try {
      return new URL(url).hostname.replace(/^www\./, "") || url;
    } catch (_) {
      return String(url || "");
    }
  }

  const api = { HOME_URL, resolve, isUrlLike, displayHost };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  else root.JarvisResolver = api;
})(typeof window !== "undefined" ? window : globalThis);
