/**
 * MARCUS Harness tool catalogue.
 *  - server tools run here on the Brain (web, memory, utilities, planning).
 *  - phone tools are sent back to the Android app, which runs them on the
 *    phone (with an Allow prompt for anything sensitive) and posts results.
 */
import { webSearch, readWebPage } from "../skills/web-skills.mjs";
import {
  getWeather, getNews, translate, convertUnit, solveMath, convertCurrency,
  getStockPrice, getWikipediaSummary, getYoutubeTranscript
} from "../skills/utility-skills.mjs";
import { MemoryEngine } from "../memory/memory-engine.mjs";

const obj = (properties, required = []) => ({ type: "object", properties, required, additionalProperties: false });
const S = (description) => ({ type: "string", description });
const I = (description) => ({ type: "integer", description });
const B = (description) => ({ type: "boolean", description });

export const SERVER_TOOLS = [
  { name: "web_search", description: "Search the live web. Use for anything current, factual or that you are unsure about.", parameters: obj({ query: S("Search query"), count: I("Results 1-8") }, ["query"]) },
  { name: "read_web_page", description: "Fetch a public web page and return its readable text.", parameters: obj({ url: S("https URL") }, ["url"]) },
  { name: "weather", description: "Current weather and forecast for a city.", parameters: obj({ city: S("City name") }, ["city"]) },
  { name: "news", description: "Top news headlines.", parameters: obj({ category: S("general|business|technology|sports|entertainment|science|health"), country: S("2-letter country code, default in") }) },
  { name: "wikipedia", description: "Wikipedia summary of a topic.", parameters: obj({ query: S("Topic") }, ["query"]) },
  { name: "youtube_transcript", description: "Transcript of a YouTube video, to summarise or answer questions about it.", parameters: obj({ url: S("YouTube URL") }, ["url"]) },
  { name: "stock_price", description: "Latest stock price (use NSE suffix .NS for Indian stocks, e.g. RELIANCE.NS).", parameters: obj({ symbol: S("Ticker") }, ["symbol"]) },
  { name: "convert_currency", description: "Convert money between currencies at the latest rate.", parameters: obj({ amount: { type: "number" }, from: S("ISO code"), to: S("ISO code") }, ["amount", "from", "to"]) },
  { name: "convert_unit", description: "Convert units (length, weight, temperature, …).", parameters: obj({ value: { type: "number" }, from: S("unit"), to: S("unit") }, ["value", "from", "to"]) },
  { name: "calculate", description: "Evaluate a math expression exactly. Always use this instead of mental arithmetic.", parameters: obj({ expression: S("e.g. (2450*12)/7") }, ["expression"]) },
  { name: "translate", description: "Translate text.", parameters: obj({ text: S("Text"), to: S("Target language code e.g. hi, en") }, ["text", "to"]) },
  { name: "remember", description: "Save a lasting fact about the user (preference, relation, routine, goal) to long-term memory. Never save passwords, OTPs, card or bank numbers.", parameters: obj({ fact: S("One clear sentence"), importance: I("1-5") }, ["fact"]) },
  { name: "recall_memory", description: "Search long-term memory about the user.", parameters: obj({ query: S("What to look for") }, ["query"]) },
  { name: "update_plan", description: "Write or update your step-by-step plan for a multi-step task. Call it first for any task with 3+ steps, then tick steps off as you go.", parameters: obj({ steps: { type: "array", items: { type: "string" } }, done: I("How many steps are finished") }, ["steps"]) },
  { name: "current_time", description: "Current date and time in India (IST).", parameters: obj({}) },
  { name: "founder_capture", description: "Capture a quick thought, todo, follow-up, bug, idea, decision, lead, invoice or meeting into the founder board. Due hints like 'kal shaam 6' are parsed. Use this whenever the user says 'note:', 'todo:', 'followup:', 'bug:', 'idea:' etc.", parameters: obj({ text: S("Full line, e.g. 'followup: Ravi ko quote bhejna kal 6'"), type: S("Optional type: todo|followup|idea|bug|decision|lead|invoice|meeting|note") }, ["text"]) },
  { name: "founder_board", description: "Read the founder board: overdue items, due today, upcoming, backlog and top 3 next actions.", parameters: obj({ filter: S("Optional type filter e.g. followup, bug, todo") }) },
  { name: "founder_done", description: "Mark a founder board item done by its id or by matching text.", parameters: obj({ id: S("Item id"), text: S("Text to match") }) }
];

export const PHONE_TOOLS = [
  { name: "phone_action", description: "Run a quick device action. action: flashlight_on|flashlight_off|volume_up|volume_down|volume_set|mute|dnd_on|dnd_off|brightness|wifi_settings|bluetooth_settings|battery_settings|lock_screen|screenshot|media_play_pause|media_next|media_previous|set_alarm|set_timer|set_reminder.", parameters: obj({ action: S("One of the listed actions"), value: S("Level 0-100, HH:MM for alarm, seconds for timer, reminder text, etc."), when: S("For set_reminder: natural time like 'in 20 minutes' or '7 pm'") }, ["action"]) },
  { name: "open_app", description: "Open an installed app by name.", parameters: obj({ app: S("App name e.g. WhatsApp, YouTube, Zomato") }, ["app"]) },
  { name: "open_url", description: "Open a URL or deep link on the phone.", parameters: obj({ url: S("https URL or deep link") }, ["url"]) },
  { name: "read_screen", description: "Get a numbered list of what is on the phone screen right now (needs Accessibility). Use before tap/type.", parameters: obj({}) },
  { name: "tap", description: "Tap element number N from the latest read_screen.", parameters: obj({ index: I("Element number"), label: S("What you are tapping") }, ["index", "label"]) },
  { name: "type_text", description: "Type text into element N from the latest read_screen. Never type passwords, OTPs or PINs.", parameters: obj({ index: I("Element number"), text: S("Text") }, ["index", "text"]) },
  { name: "scroll", description: "Scroll the screen.", parameters: obj({ direction: S("up|down") }, ["direction"]) },
  { name: "navigate", description: "System navigation.", parameters: obj({ action: S("back|home|recents|notifications") }, ["action"]) },
  { name: "wait", description: "Wait for the screen to load.", parameters: obj({ seconds: I("1-8") }, ["seconds"]) },
  { name: "call_contact", description: "Phone call a contact or number. Asks the user to Allow.", parameters: obj({ who: S("Contact name or number") }, ["who"]) },
  { name: "send_sms", description: "Send an SMS. Asks the user to Allow.", parameters: obj({ who: S("Contact name or number"), text: S("Message") }, ["who", "text"]) },
  { name: "send_whatsapp", description: "Send a WhatsApp message. Asks the user to Allow.", parameters: obj({ who: S("Contact name"), text: S("Message") }, ["who", "text"]) },
  { name: "schedule_message", description: "Schedule an SMS or WhatsApp for later. Asks the user to Allow.", parameters: obj({ who: S("Contact"), text: S("Message"), channel: S("sms|whatsapp"), when: S("Natural time, e.g. 'raat 12 baje', 'kal subah 9 baje', '10 minute baad'") }, ["who", "text", "channel", "when"]) },
  { name: "read_notifications", description: "Recent notifications on the phone (sensitive ones are redacted).", parameters: obj({ limit: I("1-15") }) },
  { name: "reply_notification", description: "Reply to a chat notification via its reply button. Asks the user to Allow.", parameters: obj({ app: S("App, e.g. WhatsApp"), sender: S("Sender name as shown"), text: S("Reply") }, ["app", "sender", "text"]) },
  { name: "get_location", description: "The phone's current location with address and a maps link.", parameters: obj({}) },
  { name: "find_nearby", description: "Open Maps showing nearby places.", parameters: obj({ what: S("e.g. petrol pump, cafe") }, ["what"]) },
  { name: "gmail_read", description: "Read emails from the user's Gmail.", parameters: obj({ unread_only: B("Only unread"), query: S("Sender or subject filter, optional"), limit: I("1-10") }) },
  { name: "gmail_send", description: "Send an email from the user's Gmail. Asks the user to Allow.", parameters: obj({ to: S("Email address"), subject: S("Subject"), body: S("Body") }, ["to", "subject", "body"]) },
  { name: "screen_recall", description: "Search what the user saw on their screen in the last 7 days (only if Screen Recall is on).", parameters: obj({ query: S("What to look for") }, ["query"]) },
  { name: "screen_time", description: "App usage / screen time report.", parameters: obj({ period: S("today|week") }) },
  { name: "expenses", description: "Spending summary from payment notifications (if Kharcha tracker is on).", parameters: obj({ period: S("today|yesterday|week|month") }) },
  { name: "phone_health", description: "Battery, temperature, storage, RAM and uptime with tips.", parameters: obj({}) },
  { name: "auto_reply", description: "Turn auto-reply mode on or off.", parameters: obj({ on: B("on/off"), mode: S("driving|busy|sleep|meeting|gym"), minutes: I("Optional duration") }, ["on"]) },
  { name: "browser_navigate", description: "Load an HTTPS URL in Marcus's BACKGROUND in-app browser (phone screen stays free; cookies shared with the visible browser). Set show=true only when the user wants to see the page.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), url: S("https URL"), show: B("Open visibly on screen instead of background (default false)") }, ["url"]) },
  { name: "browser_wait", description: "Wait up to 15s for the background page to finish loading, or until a specific text appears. Honest timeout if it never happens.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), ms: I("Milliseconds 200-15000, default 3000"), until_text: S("Optional text to wait for on the page") }) },
  { name: "browser_read_dom", description: "List numbered visible interactive elements (index, tag, type, label, href, select options) on the current background browser page. Password fields are blocked; file uploads need the user.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), query: S("Optional filter on label/tag") }) },
  { name: "browser_click", description: "Human-like click in the background browser by element index from browser_read_dom, visible button/link text, or CSS selector. Sending/paying/submitting/deleting asks Allow. Verify afterwards with browser_page_text.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), index: I("Element number from latest browser_read_dom"), text: S("Visible label/text to click"), selector: S("CSS selector"), label: S("What you are clicking") }, ["label"]) },
  { name: "browser_fill", description: "Clear and type text into an input/textarea/contenteditable by index, selector or visible label. Never type passwords, OTPs, PINs or card numbers; file inputs are refused.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), index: I("Element number"), selector: S("CSS selector"), text: S("Text to type") }, ["text"]) },
  { name: "browser_press", description: "Press a keyboard key on the focused element: Enter, Tab, Escape, Backspace, ArrowDown, ArrowUp or Space (like a human using the keyboard).", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), key: S("Key name") }, ["key"]) },
  { name: "browser_select", description: "Choose an option in a dropdown (<select>) by value or visible option text.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), index: I("Element number"), selector: S("CSS selector"), value: S("Option value or text") }, ["value"]) },
  { name: "browser_check", description: "Check or uncheck a checkbox/radio button by index or selector.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), index: I("Element number"), selector: S("CSS selector"), checked: B("true to check, false to uncheck") }, ["checked"]) },
  { name: "browser_hover", description: "Hover/focus an element (useful for menus and tooltips that open on mouseover).", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), index: I("Element number"), selector: S("CSS selector") }) },
  { name: "browser_scroll", description: "Scroll the background browser page by direction/amount, to a numbered element, or to the bottom (infinite scroll).", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), direction: S("up|down"), amount: I("Pixels 100-3000"), to_index: I("Scroll element number into view"), to_bottom: B("Jump to page bottom") }) },
  { name: "browser_page_text", description: "Read visible text, URL, title and readyState of the current background browser page to verify what actually happened.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), max_chars: I("Max characters 500-16000, default 8000") }) },
  { name: "browser_find", description: "Find text on the current page and return match count plus surrounding snippets.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), text: S("Text to find") }, ["text"]) },
  { name: "browser_extract", description: "Extract structured page content: links, headings, forms (with fields), tables or plain text.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"), kind: S("links|headings|forms|tables|text") }, ["kind"]) },
  { name: "browser_back", description: "Go back one page in the background browser history.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"),}) },
  { name: "browser_forward", description: "Go forward one page in the background browser history.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"),}) },
  { name: "browser_reload", description: "Reload the current background browser page.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"),}) },
  { name: "browser_tabs", description: "Manage background browser tabs (up to 6): list, new (optional url), switch (tab_id), close (tab_id).", parameters: obj({ action: S("list|new|switch|close"), tab_id: S("Tab id e.g. bg-2"), url: S("HTTPS URL for new tab") }, ["action"]) },
  { name: "browser_show", description: "Bring the current background browser page onto the phone screen in the visible Jarvis Browser (for login, CAPTCHA, file upload or user review).", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"),}) },
  { name: "browser_hide", description: "Return to the hidden background browser so the user's screen is free again.", parameters: obj({ task_id: S("Optional browser task id to target its dedicated tab during multi-tasking"),}) },
  { name: "browser_inspect", description: "Read the latest Inspect / DevTools snapshot the user saved in Jarvis Browser (DOM elements, console logs, evaluated JS or page HTML).", parameters: obj({}) },
  { name: "browser_tasks", description: "Run several independent background browser tasks in parallel (max 3 at once, each in its own tab with its own DOM index; screen stays free). action: list|status|new|results|pause|resume|cancel. For new, pass goal and urls (array of https URLs) and optional kind (research|monitor|collect|navigate).", parameters: obj({ action: S("list|status|new|results|pause|resume|cancel"), goal: S("Task goal for new"), urls: { type: "array", items: S("https URL") }, kind: S("Optional kind: research|monitor|collect|navigate"), task_id: S("Task id for results/pause/resume/cancel") }, ["action"]) },
  { name: "browser_checkpoint", description: "Save or read persistent browser session checkpoints so logged-in sessions and paused tasks resume cleanly. action: list|save|read|close. Cookies persist on the phone; never save passwords or OTPs.", parameters: obj({ action: S("list|save|read|close"), session_id: S("Session id"), checkpoint: S("Short checkpoint note to save"), status: S("Optional status"), note: S("Optional note") }, ["action"]) },
  { name: "browser_research", description: "Deterministic on-device multi-site research: opens up to 4 HTTPS URLs in dedicated background tabs, reads them, and returns a structured brief with sources, ranked findings, open checks and a short draft (0 Brain tokens). Hands off honestly on CAPTCHA/login.", parameters: obj({ goal: S("What to research"), urls: { type: "array", items: S("https URL") } }, ["goal", "urls"]) },
  { name: "browser_visual", description: "Visual/layout check of a background browser tab: viewport, visible text density, offscreen/clipped or tiny tap targets, overlapping boxes, broken images, blank-page detection plus an on-device JPEG screenshot path. Structural cues only — never claim to have seen raw pixels.", parameters: obj({ task_id: S("Optional task tab id") }) },
  { name: "browser_handoff", description: "Smart handoff for CAPTCHA, login/OTP, file upload, payment or bot blocks. action: scan (detect wall), show (bring that tab onto the phone screen for Saif), resume (return to background and continue from the checkpoint). Never bypass a wall.", parameters: obj({ action: S("scan|show|resume"), task_id: S("Optional task tab id") }, ["action"]) },
  { name: "browser_workflow", description: "Run a multi-step browser workflow in one dedicated tab with verification after every step, checkpointing and honest CAPTCHA/login handoff. action: start|status|pause|resume|cancel|results. Steps are [{action: open|wait|read|find|click|fill|extract|verify|done, value, label}]; if no steps given, a deterministic research workflow is built from goal + urls.", parameters: obj({ action: S("start|status|pause|resume|cancel|results"), goal: S("Workflow goal"), steps: { type: "array", items: obj({ action: S("open|wait|read|find|click|fill|extract|verify|done"), value: S("URL, text, ms or query"), label: S("Step label") }) }, urls: { type: "array", items: S("https URL") }, workflow_id: S("Workflow id") }, ["action"]) },
  { name: "browser_windows", description: "Control Saif's on-screen multi-screen browser workspace (up to 6 live panes at once, expand/shrink/tile/switch, plus honest phone-app tiles). action: list|open|add_app|expand|shrink|tile|close|switch.", parameters: obj({ action: S("list|open|add_app|expand|shrink|tile|close|switch"), url: S("https URL or query for open"), app: S("Phone app name for add_app"), title: S("Optional pane title"), pane_id: S("Pane id e.g. w2") }, ["action"]) },
  { name: "github_status", description: "Read-only readiness check for the voice-driven GitHub dev agent (configured repo, server-side token present, safety rules).", parameters: obj({}) },
  { name: "github_push", description: "Create a prefixed branch and commit up to 8 bounded text files to Saif's configured GitHub repo after an explicit Allow prompt on his phone. Never writes to main/master; no secrets or binaries.", parameters: obj({ branch: S("Branch starting with arena/marcus-"), message: S("Commit message"), files: { type: "array", items: obj({ path: S("Relative POSIX file path"), content: S("Full text content") }) }, base: S("Optional base branch") }, ["branch", "message", "files"]) },
  { name: "github_pr", description: "Open a pull request from a Marcus branch to Saif's configured GitHub repo after an explicit Allow on his phone.", parameters: obj({ branch: S("Head branch"), title: S("PR title"), body: S("Optional PR body"), base: S("Optional base branch") }, ["branch", "title"]) },
  { name: "github_merge", description: "Merge a pull request ONLY after an explicit Allow on the phone AND GitHub reports green CI check runs; refuses dirty or unverified PRs.", parameters: obj({ number: I("PR number"), sha: S("Optional head commit SHA") }, ["number"]) },
  { name: "deck_list", description: "List cloud-backed screen elements (cards) on Saif's light phone dashboard, with cached payload status.", parameters: obj({}) },
  { name: "deck_add", description: "Add a cloud-backed screen element to Saif's phone dashboard from the Brain's allow-listed endpoints (small cached JSON; no APK update needed).", parameters: obj({ title: S("Card title"), endpoint: S("Allow-listed /api/... endpoint"), refresh_sec: I("Refresh seconds 0-86400") }, ["title", "endpoint"]) },
  { name: "deck_refresh", description: "Refresh one or all cloud-backed screen cards from the Brain into the encrypted on-device cache.", parameters: obj({ id: S("Optional card id") }) },
  { name: "code_search", description: "Search the code repository configured on the Brain from the phone (read-only, explicit READ_CODE confirmation). No laptop needed.", parameters: obj({ query: S("Search query"), path: S("Optional relative path") }, ["query"]) },
  { name: "dev_sandbox", description: "Run a short command in Marcus's approval-gated ephemeral cloud sandbox on the Brain — no laptop needed. Requires the user's Allow on the phone; returns real stdout/exit code or an honest setup error.", parameters: obj({ command: S("Shell command"), timeout_ms: I("1000-30000") }, ["command"]) },
  { name: "ask_user", description: "Ask the user a short question when you truly cannot continue without their answer (e.g. which of two contacts). Ends this run; their reply continues it.", parameters: obj({ question: S("Question") }, ["question"]) }
];

export const PHONE_TOOL_NAMES = new Set(PHONE_TOOLS.map((t) => t.name));
export const ALL_TOOLS = [...SERVER_TOOLS, ...PHONE_TOOLS];

const clip = (v, n = 6000) => {
  const s = typeof v === "string" ? v : JSON.stringify(v);
  return s.length > n ? `${s.slice(0, n)}… [cut]` : s;
};
const SECRET_RE = /\b(otp|password|passcode|pin|cvv|\d{12,19})\b/i;

export async function runServerTool(name, args = {}, { store, deviceId, state } = {}) {
  switch (name) {
    case "web_search": return clip(await webSearch({ query: String(args.query || ""), count: Math.min(8, Math.max(1, args.count || 5)) }));
    case "read_web_page": return clip(await readWebPage({ url: String(args.url || ""), maxLength: 7000 }), 8000);
    case "weather": return clip(await getWeather({ city: args.city || "Patna" }));
    case "news": return clip(await getNews({ category: args.category || "general", country: args.country || "in", count: 6 }));
    case "wikipedia": return clip(await getWikipediaSummary({ query: String(args.query || "") }));
    case "youtube_transcript": return clip(await getYoutubeTranscript({ url: String(args.url || "") }), 9000);
    case "stock_price": return clip(await getStockPrice({ symbol: String(args.symbol || "") }));
    case "convert_currency": return clip(await convertCurrency({ amount: Number(args.amount), from: args.from, to: args.to }));
    case "convert_unit": return clip(convertUnit({ value: Number(args.value), from: args.from, to: args.to }));
    case "calculate": return clip(solveMath({ expression: String(args.expression || "") }));
    case "translate": return clip(await translate({ text: String(args.text || ""), to: args.to || "en" }));
    case "current_time": return new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata", dateStyle: "full", timeStyle: "short" });
    case "founder_capture": {
      const { addCapture } = await import("../founder/board.mjs");
      const item = await addCapture(store, { text: String(args.text || ""), type: args.type, deviceId });
      return `Saved [${item.type}] ${item.text}${item.due_at ? ` (due ${new Date(item.due_at).toLocaleString("en-IN", { timeZone: "Asia/Kolkata" })})` : ""} · id=${item.id}`;
    }
    case "founder_board": {
      const { founderBrief } = await import("../founder/board.mjs");
      return clip((await founderBrief(store, { deviceId })).text, 5000);
    }
    case "founder_done": {
      const { completeCapture } = await import("../founder/board.mjs");
      const item = await completeCapture(store, { id: args.id, text: args.text, deviceId });
      return item ? `Marked done: [${item.type}] ${item.text}` : "No open board item matched.";
    }
    case "update_plan": {
      state.plan = { steps: (args.steps || []).slice(0, 15).map(String), done: Number(args.done || 0) };
      return `Plan saved (${state.plan.done}/${state.plan.steps.length} done).`;
    }
    case "remember": {
      const fact = String(args.fact || "").trim();
      if (!fact || SECRET_RE.test(fact)) return "Not saved: empty or looks like a secret.";
      const mem = new MemoryEngine(store);
      await mem.remember({ content: fact.slice(0, 400), importance: Math.min(5, Math.max(1, args.importance || 3)), deviceId, source: "agent", tags: ["harness"] });
      return "Saved to long-term memory.";
    }
    case "recall_memory": {
      const mem = new MemoryEngine(store);
      const rows = await mem.recall(String(args.query || ""), { limit: 8 }); // owner-wide across Saif's devices
      return rows?.length ? rows.map((m) => `- ${m.content}`).join("\n") : "Nothing in memory about that.";
    }
    default: return `Unknown tool ${name}`;
  }
}
