/**
 * MARCUS — Live Page Inspector
 * Kisi bhi web page ko live inspect karo:
 * - Structure nikalo (headings, links, images, forms)
 * - Text content extract karo
 * - Specific elements dhoondho
 * - Page changes monitor karo
 * - Visual representation banao
 *
 * HTML parsing is dependency-free; network access uses the bounded public fetcher.
 */
import { fetchPublic, PublicFetchError } from "../security/public-fetch.mjs";

// ==================== HTML PARSING ====================

/**
 * HTML ko parse karke structured data nikalo
 */
export function parseHTML(html) {
  const result = {
    title: "",
    meta: {},
    headings: [],
    links: [],
    images: [],
    forms: [],
    inputs: [],
    buttons: [],
    scripts: [],
    styles: [],
    iframes: [],
    text: "",
    structure: []
  };

  if (!html || typeof html !== "string") return result;

  // Remove comments
  const clean = html.replace(/<!--[\s\S]*?-->/g, "");

  // Title
  const titleMatch = clean.match(/<title[^>]*>([\s\S]*?)<\/title>/i);
  if (titleMatch) result.title = titleMatch[1].trim();

  // Meta tags
  const metaMatches = clean.matchAll(/<meta\s+([^>]+)>/gi);
  for (const m of metaMatches) {
    const attrs = parseAttributes(m[1]);
    const key = attrs.name || attrs.property || attrs["http-equiv"];
    if (key) result.meta[key] = attrs.content || "";
  }

  // Headings (h1-h6)
  const headingMatches = clean.matchAll(/<(h[1-6])[^>]*>([\s\S]*?)<\/\1>/gi);
  for (const m of headingMatches) {
    result.headings.push({
      level: parseInt(m[1][1]),
      text: stripTags(m[2]).trim()
    });
  }

  // Links
  const linkMatches = clean.matchAll(/<a\s+([^>]*)>([\s\S]*?)<\/a>/gi);
  for (const m of linkMatches) {
    const attrs = parseAttributes(m[1]);
    if (attrs.href) {
      result.links.push({
        href: attrs.href,
        text: stripTags(m[2]).trim(),
        title: attrs.title || "",
        target: attrs.target || ""
      });
    }
  }

  // Images
  const imgMatches = clean.matchAll(/<img\s+([^>]+)>/gi);
  for (const m of imgMatches) {
    const attrs = parseAttributes(m[1]);
    if (attrs.src) {
      result.images.push({
        src: attrs.src,
        alt: attrs.alt || "",
        width: attrs.width || "",
        height: attrs.height || ""
      });
    }
  }

  // Forms
  const formMatches = clean.matchAll(/<form\s+([^>]*)>([\s\S]*?)<\/form>/gi);
  for (const m of formMatches) {
    const attrs = parseAttributes(m[1]);
    const innerInputs = [];
    const inputMatches = m[2].matchAll(/<(input|textarea|select)\s+([^>]+)>/gi);
    for (const im of inputMatches) {
      const iattrs = parseAttributes(im[2]);
      innerInputs.push({
        type: im[1],
        name: iattrs.name || iattrs.id || "",
        inputType: iattrs.type || (im[1] === "textarea" ? "textarea" : im[1] === "select" ? "select" : "text"),
        placeholder: iattrs.placeholder || "",
        required: iattrs.required !== undefined,
        value: iattrs.value || ""
      });
    }
    result.forms.push({
      action: attrs.action || "",
      method: (attrs.method || "GET").toUpperCase(),
      inputs: innerInputs
    });
  }

  // Standalone inputs (outside forms)
  const inputMatches = clean.matchAll(/<(input|textarea|select)\s+([^>]+)>/gi);
  for (const m of inputMatches) {
    const attrs = parseAttributes(m[2]);
    result.inputs.push({
      type: m[1],
      name: attrs.name || attrs.id || "",
      inputType: attrs.type || m[1],
      placeholder: attrs.placeholder || "",
      required: attrs.required !== undefined,
      value: attrs.value || ""
    });
  }

  // Buttons
  const btnMatches = clean.matchAll(/<button\s+([^>]*)>([\s\S]*?)<\/button>/gi);
  for (const m of btnMatches) {
    const attrs = parseAttributes(m[1]);
    result.buttons.push({
      text: stripTags(m[2]).trim(),
      type: attrs.type || "button",
      name: attrs.name || attrs.id || ""
    });
  }

  // Scripts
  const scriptMatches = clean.matchAll(/<script\s+([^>]*)>([\s\S]*?)<\/script>/gi);
  for (const m of scriptMatches) {
    const attrs = parseAttributes(m[1]);
    result.scripts.push({
      src: attrs.src || "",
      type: attrs.type || "",
      content: attrs.src ? "" : m[2].substring(0, 500)
    });
  }

  // Styles
  const styleMatches = clean.matchAll(/<style[^>]*>([\s\S]*?)<\/style>/gi);
  for (const m of styleMatches) {
    result.styles.push(m[1].substring(0, 500));
  }

  // Iframes
  const iframeMatches = clean.matchAll(/<iframe\s+([^>]+)>/gi);
  for (const m of iframeMatches) {
    const attrs = parseAttributes(m[1]);
    result.iframe.push({
      src: attrs.src || "",
      width: attrs.width || "",
      height: attrs.height || "",
      title: attrs.title || ""
    });
  }

  // Extract readable text
  result.text = extractText(clean);

  // Build structure tree
  result.structure = buildStructure(clean);

  return result;
}

/**
 * HTML attributes ko parse karo
 */
function parseAttributes(attrString) {
  const attrs = {};
  const regex = /(\w[\w-]*)\s*=\s*"([^"]*)"|(\w[\w-]*)\s*=\s*'([^']*)'|(\w[\w-]*)\s*=\s*([^\s>]+)/g;
  let m;
  while ((m = regex.exec(attrString)) !== null) {
    const key = m[1] || m[3] || m[5];
    const value = m[2] || m[4] || m[6] || "";
    if (key) attrs[key.toLowerCase()] = value;
  }
  // Boolean attributes
  const boolRegex = /\s(\w[\w-]*)(?=\s|>|$)/g;
  while ((m = boolRegex.exec(attrString)) !== null) {
    if (!attrs[m[1].toLowerCase()]) attrs[m[1].toLowerCase()] = true;
  }
  return attrs;
}

/**
 * HTML tags strip karo, text nikalo
 */
function stripTags(html) {
  return html
    .replace(/<script[\s\S]*?<\/script>/gi, "")
    .replace(/<style[\s\S]*?<\/style>/gi, "")
    .replace(/<[^>]+>/g, " ")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/\s+/g, " ")
    .trim();
}

/**
 * HTML se readable text extract karo
 */
function extractText(html) {
  let text = html
    .replace(/<script[\s\S]*?<\/script>/gi, " ")
    .replace(/<style[\s\S]*?<\/style>/gi, " ")
    .replace(/<nav[\s\S]*?<\/nav>/gi, " ")
    .replace(/<footer[\s\S]*?<\/footer>/gi, " ")
    .replace(/<!--[\s\S]*?-->/g, " ")
    .replace(/<[^>]+>/g, "\n")
    .replace(/&nbsp;/g, " ")
    .replace(/&amp;/g, "&")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/\n\s*\n/g, "\n")
    .replace(/[ \t]+/g, " ");

  return text
    .split("\n")
    .map(line => line.trim())
    .filter(line => line.length > 0)
    .join("\n")
    .substring(0, 5000);
}

/**
 * HTML structure tree banao (simplified)
 */
function buildStructure(html) {
  const structure = [];
  const tagRegex = /<(h[1-6]|p|div|section|article|nav|header|footer|main|aside|ul|ol|li|table|tr|td|th|form|button|a|img|input|select|textarea|iframe|video|audio|canvas)\b[^>]*>/gi;
  let depth = 0;
  let m;
  const stack = [];

  while ((m = tagRegex.exec(html)) !== null) {
    const tag = m[1].toLowerCase();
    const isClosing = false;

    // Track nesting
    if (["div", "section", "article", "nav", "header", "footer", "main", "aside", "ul", "ol", "table", "form"].includes(tag)) {
      if (stack.length > 0 && stack[stack.length - 1] === tag) {
        stack.pop();
        depth = Math.max(0, depth - 1);
      } else {
        stack.push(tag);
        depth++;
        if (depth <= 3) { // Only show top 3 levels
          structure.push({
            tag,
            depth,
            attrs: parseAttributes(m[0].replace(/^</, "").replace(/\/?>$/, ""))
          });
        }
      }
    } else if (depth <= 3) {
      structure.push({
        tag,
        depth,
        attrs: parseAttributes(m[0].replace(/^</, "").replace(/\/?>$/, ""))
      });
    }
  }

  return structure.slice(0, 50);
}

// ==================== PAGE INSPECTION ====================

/**
 * URL fetch karo aur inspect karo
 */
export async function inspectPage(url, options = {}) {
  const { includeHTML = false, fetchImpl = fetchPublic, timeoutMs = 5000 } = options;
  const maxText = Math.max(1, Math.min(100_000, Number.isFinite(Number(options.maxText)) ? Math.floor(Number(options.maxText)) : 5000));

  try {
    const response = await fetchImpl(url, {
      timeoutMs,
      maxBytes: Math.min(2_000_000, Math.max(100_000, maxText * 4)),
      headers: {
        "User-Agent": "Mozilla/5.0 (compatible; JARVIS-Inspector/1.0)",
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "en-US,en;q=0.5"
      }
    });

    if (!response.ok) {
      return {
        ok: false,
        url,
        error: `HTTP ${response.status}: ${response.statusText}`,
        status: response.status
      };
    }

    const contentType = response.headers.get("content-type") || "";
    const html = await response.text();
    const parsed = parseHTML(html);

    const result = {
      ok: true,
      url,
      finalUrl: response.finalUrl || response.url || url,
      status: response.status,
      contentType,
      size: html.length,
      title: parsed.title,
      meta: parsed.meta,
      headings: parsed.headings,
      links: parsed.links.slice(0, 50),
      images: parsed.images.slice(0, 30),
      forms: parsed.forms,
      inputs: parsed.inputs.slice(0, 30),
      buttons: parsed.buttons.slice(0, 20),
      scripts: parsed.scripts.filter(s => s.src).slice(0, 20),
      text: parsed.text.substring(0, maxText),
      structure: parsed.structure,
      stats: {
        totalLinks: parsed.links.length,
        totalImages: parsed.images.length,
        totalForms: parsed.forms.length,
        totalInputs: parsed.inputs.length,
        totalScripts: parsed.scripts.length,
        headings: parsed.headings.length
      }
    };

    if (includeHTML) {
      result.html = html.substring(0, 20000);
    }

    return result;
  } catch (err) {
    if (err instanceof PublicFetchError && err.code === "FETCH_TIMEOUT") {
      return { ok: false, url, error: "Request timeout" };
    }
    return {
      ok: false,
      url,
      error: err instanceof PublicFetchError ? err.message : "The page request could not be completed."
    };
  }
}

/**
 * Page ke specific element nikalo
 */
export async function getElementInfo(url, selector) {
  const page = await inspectPage(url, { maxText: 100000 });

  if (!page.ok) return page;

  // Simple selector matching (tag, .class, #id, [attr])
  let elements = [];

  if (selector.startsWith("#")) {
    // ID selector
    const id = selector.substring(1);
    const regex = new RegExp(`<[^>]+id=["']${escapeRegex(id)}["'][^>]*>`, "gi");
    const matches = page.html ? page.html.match(regex) : [];
    elements = matches ? matches.map(m => ({ raw: m, attrs: parseAttributes(m) })) : [];
  } else if (selector.startsWith(".")) {
    // Class selector
    const cls = selector.substring(1);
    const regex = new RegExp(`<[^>]+class=["'][^"']*${escapeRegex(cls)}[^"']*["'][^>]*>`, "gi");
    const matches = page.html ? page.html.match(regex) : [];
    elements = matches ? matches.map(m => ({ raw: m, attrs: parseAttributes(m) })) : [];
  } else if (selector.startsWith("[")) {
    // Attribute selector
    const attrMatch = selector.match(/\[([\w-]+)(?:=["']?([^"'\]]*)["']?)?\]/);
    if (attrMatch) {
      const [, attrName, attrValue] = attrMatch;
      const regex = attrValue
        ? new RegExp(`<[^>]+${escapeRegex(attrName)}=["']${escapeRegex(attrValue)}["'][^>]*>`, "gi")
        : new RegExp(`<[^>]+${escapeRegex(attrName)}[^>]*>`, "gi");
      const matches = page.html ? page.html.match(regex) : [];
      elements = matches ? matches.map(m => ({ raw: m, attrs: parseAttributes(m) })) : [];
    }
  } else {
    // Tag selector
    const regex = new RegExp(`<${escapeRegex(selector)}\\b[^>]*>`, "gi");
    const matches = page.html ? page.html.match(regex) : [];
    elements = matches ? matches.map(m => ({ raw: m, attrs: parseAttributes(m) })) : [];
  }

  return {
    ok: true,
    url,
    selector,
    count: elements.length,
    elements: elements.slice(0, 20).map(e => ({
      tag: e.raw.match(/^<(\w+)/)?.[1] || "",
      attrs: e.attrs,
      text: stripTags(e.raw)
    }))
  };
}

/**
 * Page ke saare links nikalo
 */
export async function getLinks(url) {
  const page = await inspectPage(url);
  if (!page.ok) return page;

  return {
    ok: true,
    url,
    total: page.stats.totalLinks,
    links: page.links.map(l => ({
      href: resolveURL(url, l.href),
      text: l.text,
      title: l.title
    }))
  };
}

/**
 * Page ke saare images nikalo
 */
export async function getImages(url) {
  const page = await inspectPage(url);
  if (!page.ok) return page;

  return {
    ok: true,
    url,
    total: page.stats.totalImages,
    images: page.images.map(img => ({
      src: resolveURL(url, img.src),
      alt: img.alt,
      width: img.width,
      height: img.height
    }))
  };
}

/**
 * Page ka text content nikalo (readable)
 */
export async function getPageText(url) {
  const page = await inspectPage(url, { maxText: 10000 });
  if (!page.ok) return page;

  return {
    ok: true,
    url,
    title: page.title,
    text: page.text,
    headings: page.headings
  };
}

/**
 * Page ke meta tags (SEO, Open Graph) nikalo
 */
export async function getPageMeta(url) {
  const page = await inspectPage(url);
  if (!page.ok) return page;

  return {
    ok: true,
    url,
    title: page.title,
    meta: page.meta,
    stats: page.stats
  };
}

/**
 * Page ke forms nikalo
 */
export async function getForms(url) {
  const page = await inspectPage(url);
  if (!page.ok) return page;

  return {
    ok: true,
    url,
    total: page.stats.totalForms,
    forms: page.forms
  };
}

/**
 * Page ka structure tree nikalo
 */
export async function getPageStructure(url) {
  const page = await inspectPage(url);
  if (!page.ok) return page;

  return {
    ok: true,
    url,
    title: page.title,
    structure: page.structure,
    headings: page.headings
  };
}

// ==================== LIVE MONITORING ====================

/**
 * Page ko monitor karo — changes detect karo
 * Returns a function to stop monitoring
 */
export function monitorPage(url, { interval = 30000, onUpdate, onError, maxChecks = 100 } = {}) {
  let lastHash = "";
  let checks = 0;
  let running = true;

  const check = async () => {
    if (!running || checks >= maxChecks) return;

    try {
      const page = await inspectPage(url, { maxText: 10000 });
      if (!page.ok) {
        if (onError) onError(page.error);
        return;
      }

      // Create hash of content
      const hash = simpleHash(JSON.stringify({
        title: page.title,
        text: page.text,
        stats: page.stats
      }));

      if (hash !== lastHash) {
        lastHash = hash;
        if (onUpdate) onUpdate({
          url,
          timestamp: new Date().toISOString(),
          checkNumber: checks + 1,
          data: page
        });
      }
    } catch (err) {
      if (onError) onError(err.message);
    }

    checks++;

    if (running && checks < maxChecks) {
      setTimeout(check, interval);
    }
  };

  // Initial check
  check();

  return {
    stop: () => { running = false; },
    getChecks: () => checks
  };
}

/**
 * Do pages compare karo
 */
export async function comparePages(url1, url2) {
  const [page1, page2] = await Promise.all([
    inspectPage(url1),
    inspectPage(url2)
  ]);

  if (!page1.ok) return page1;
  if (!page2.ok) return page2;

  return {
    ok: true,
    comparison: {
      url1: { url: url1, title: page1.title, stats: page1.stats },
      url2: { url: url2, title: page2.title, stats: page2.stats },
      differences: {
        title: page1.title !== page2.title,
        linkCount: page1.stats.totalLinks !== page2.stats.totalLinks,
        imageCount: page1.stats.totalImages !== page2.stats.totalImages,
        headingCount: page1.stats.headings !== page2.stats.headings
      },
      similarText: calculateSimilarity(page1.text, page2.text)
    }
  };
}

// ==================== HELPERS ====================

function escapeRegex(string) {
  return string.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function resolveURL(base, relative) {
  try {
    return new URL(relative, base).href;
  } catch {
    return relative;
  }
}

function simpleHash(str) {
  let hash = 0;
  for (let i = 0; i < str.length; i++) {
    const char = str.charCodeAt(i);
    hash = ((hash << 5) - hash) + char;
    hash |= 0;
  }
  return hash.toString(36);
}

function calculateSimilarity(text1, text2) {
  const words1 = new Set(text1.toLowerCase().split(/\s+/));
  const words2 = new Set(text2.toLowerCase().split(/\s+/));
  const intersection = new Set([...words1].filter(w => words2.has(w)));
  const union = new Set([...words1, ...words2]);
  return union.size === 0 ? 0 : intersection.size / union.size;
}

// ==================== AGENT TOOL SCHEMAS ====================

export const INSPECT_TOOLS = [
  {
    name: "inspect_page",
    description: "Fetch and inspect any web page. Returns title, headings, links, images, forms, text content, and structure.",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to inspect (must be complete with http/https)" }
      },
      required: ["url"]
    }
  },
  {
    name: "get_page_links",
    description: "Extract all links from a web page with their text and href.",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to extract links from" }
      },
      required: ["url"]
    }
  },
  {
    name: "get_page_images",
    description: "Extract all images from a web page with their src and alt text.",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to extract images from" }
      },
      required: ["url"]
    }
  },
  {
    name: "get_page_text",
    description: "Extract readable text content from a web page.",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to extract text from" }
      },
      required: ["url"]
    }
  },
  {
    name: "find_element",
    description: "Find specific elements on a page using CSS-like selectors (tag, #id, .class, [attr]).",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to search" },
        selector: { type: "string", description: "Selector: tag name, #id, .class, or [attribute]" }
      },
      required: ["url", "selector"]
    }
  },
  {
    name: "get_page_forms",
    description: "Extract all forms from a web page with their inputs and actions.",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to extract forms from" }
      },
      required: ["url"]
    }
  },
  {
    name: "get_page_meta",
    description: "Extract meta tags (SEO, Open Graph, Twitter) from a web page.",
    parameters: {
      type: "object",
      properties: {
        url: { type: "string", description: "URL to extract meta from" }
      },
      required: ["url"]
    }
  },
  {
    name: "compare_pages",
    description: "Compare two web pages and find differences.",
    parameters: {
      type: "object",
      properties: {
        url1: { type: "string", description: "First URL" },
        url2: { type: "string", description: "Second URL" }
      },
      required: ["url1", "url2"]
    }
  }
];

/**
 * Tool function dispatch
 */
export async function runInspectTool(toolName, args) {
  switch (toolName) {
    case "inspect_page":
      return inspectPage(args.url);
    case "get_page_links":
      return getLinks(args.url);
    case "get_page_images":
      return getImages(args.url);
    case "get_page_text":
      return getPageText(args.url);
    case "find_element":
      return getElementInfo(args.url, args.selector);
    case "get_page_forms":
      return getForms(args.url);
    case "get_page_meta":
      return getPageMeta(args.url);
    case "compare_pages":
      return comparePages(args.url1, args.url2);
    default:
      return { ok: false, error: `Unknown inspect tool: ${toolName}` };
  }
}
