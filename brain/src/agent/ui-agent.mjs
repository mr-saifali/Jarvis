/**
 * MARCUS — UI step agent (screen + web tasks).
 *
 * The phone sends: goal, a numbered snapshot of the current screen (from the
 * Accessibility tree) and the steps taken so far. The model returns ONE next
 * step. The phone executes it, takes a fresh snapshot and asks again.
 *
 * Safety: any step that sends, pays, buys, books, posts, deletes or submits is
 * marked `sensitive` (by the model AND by a keyword check here). The phone
 * must get the user's explicit "Allow" before running a sensitive step.
 */
import { llmJSON, llmComplete } from "../llm/index.mjs";

export const UI_ACTIONS = ["tap", "type", "scroll", "back", "home", "open_app", "open_url", "wait", "done", "ask_user"];
export const MAX_UI_STEPS = 25;

const SENSITIVE_RE = /\b(send|bhej|pay|payment|paise|upi|buy|kharid|order|place order|checkout|book|confirm|submit|post|publish|share|delete|remove|hata|transfer|withdraw|subscribe|install|sign ?up|log ?out|call|dial|accept|purchase|donate|apply)\b/i;

export function looksSensitive(step, snapshotLine = "") {
  if (!step || !["tap", "type"].includes(step.action)) return false;
  if (step.action === "type") return false;
  const text = `${step.target || ""} ${snapshotLine || ""}`;
  return SENSITIVE_RE.test(text);
}

const SCHEMA = {
  type: "object",
  properties: {
    action: { type: "string", enum: UI_ACTIONS },
    index: { type: "integer", description: "Element number from the snapshot for tap/type/scroll; -1 when not used" },
    text: { type: "string", description: "Text to type, app name for open_app, URL for open_url, question for ask_user, final answer for done" },
    direction: { type: "string", enum: ["up", "down", ""] },
    target: { type: "string", description: "Short label of the element acted on" },
    say: { type: "string", description: "One short Hinglish line telling the user what you are doing" },
    sensitive: { type: "boolean", description: "true if this step sends, pays, buys, books, posts, deletes, submits or is otherwise irreversible" }
  },
  required: ["action", "index", "text", "say", "sensitive"]
};

function systemPrompt(mode) {
  return [
    "You are Marcus, an agent that operates the user's Android phone one step at a time.",
    mode === "web"
      ? "This is a WEB task inside a mobile browser. Prefer on-page elements; use open_url only to reach a site."
      : "This is a SCREEN task across Android apps.",
    "You get the goal, a numbered list of elements on the current screen, and the history of steps.",
    "Return exactly ONE next step. Rules:",
    "- tap/type/scroll must use an index from the CURRENT snapshot.",
    "- type replaces the text of an editable field (index must be editable).",
    "- open_app takes the app name in text (e.g. 'WhatsApp'); open_url takes a full https URL.",
    "- Use wait when the screen is loading. Use back if you went the wrong way.",
    "- Mark sensitive=true for anything that sends a message, pays, buys, orders, books, posts, deletes, submits a form or cannot be undone. The user will be asked first.",
    "- Never enter passwords, OTPs, card numbers or UPI PINs. If one is needed, use ask_user.",
    "- If the goal is reached, use done and put a short result in text. If stuck after trying, use done and explain.",
    "- If something is ambiguous (which contact, which item), use ask_user with a short question.",
    "- Keep `say` under 12 words, friendly Hinglish."
  ].join("\n");
}

export function normalizeStep(raw, snapshot = "") {
  const step = raw && typeof raw === "object" ? raw : {};
  const action = UI_ACTIONS.includes(step.action) ? step.action : "done";
  const index = Number.isInteger(step.index) ? step.index : parseInt(step.index, 10);
  const out = {
    action,
    index: Number.isFinite(index) ? index : -1,
    text: String(step.text || "").slice(0, 600),
    direction: step.direction === "up" ? "up" : "down",
    target: String(step.target || "").slice(0, 120),
    say: String(step.say || "").slice(0, 160),
    sensitive: Boolean(step.sensitive)
  };
  const line = String(snapshot || "").split("\n").find((l) => l.startsWith(`[${out.index}]`)) || "";
  if (looksSensitive(out, line)) out.sensitive = true;
  if (out.action === "open_url" && !/^https:\/\//i.test(out.text)) {
    out.text = /^[\w.-]+\.[a-z]{2,}/i.test(out.text) ? `https://${out.text}` : `https://www.google.com/search?q=${encodeURIComponent(out.text)}`;
  }
  return out;
}

export async function planUiStep({ goal, mode = "screen", snapshot = "", history = [], app = "", store = null, sessionId = null }) {
  const cleanGoal = String(goal || "").trim().slice(0, 600);
  if (!cleanGoal) {
    const err = new Error("goal required");
    err.status = 400;
    throw err;
  }
  const steps = Array.isArray(history) ? history.slice(-12) : [];
  if (steps.length >= MAX_UI_STEPS) {
    return { action: "done", index: -1, text: "Step limit reached, so I stopped here.", direction: "down", target: "", say: "Bahut steps ho gaye, yahin rok raha hoon.", sensitive: false };
  }
  const historyText = steps.length
    ? steps.map((h, i) => `${i + 1}. ${String(h).slice(0, 200)}`).join("\n")
    : "(none yet)";
  const { data } = await llmJSON({
    task: "plan",
    schemaName: "ui_step",
    schema: SCHEMA,
    store,
    sessionId,
    route: "ui-agent",
    messages: [
      { role: "system", content: systemPrompt(mode === "web" ? "web" : "screen") },
      {
        role: "user",
        content: `GOAL: ${cleanGoal}\nFOREGROUND APP: ${String(app || "unknown").slice(0, 120)}\n\nSTEPS SO FAR:\n${historyText}\n\nCURRENT SCREEN:\n${String(snapshot || "(empty)").slice(0, 12000)}`
      }
    ]
  });
  return normalizeStep(data, snapshot);
}

/** Summarise a short list of emails the phone fetched over IMAP. */
export async function summarizeMail({ emails = [], question = "", store = null, sessionId = null }) {
  const list = (Array.isArray(emails) ? emails : []).slice(0, 10).map((m, i) =>
    `${i + 1}. From: ${String(m.from || "").slice(0, 120)} | Subject: ${String(m.subject || "").slice(0, 200)} | ${String(m.date || "").slice(0, 40)}\n${String(m.snippet || "").slice(0, 600)}`
  ).join("\n\n");
  const result = await llmComplete({
    task: "chat",
    store,
    sessionId,
    route: "mail",
    maxTokens: 500,
    messages: [
      { role: "system", content: "You are Marcus. Summarise the user's emails in short friendly Hinglish. Lead with what needs action. Never repeat OTPs, passwords or full account numbers." },
      { role: "user", content: `${question ? `Question: ${String(question).slice(0, 300)}\n\n` : ""}Emails:\n${list || "(no emails)"}` }
    ]
  });
  return String(result.content || "").trim();
}

/** Turn "Rahul ko mail bhejo ki kal meeting 5 baje" into a draft. */
export async function draftMail({ instruction = "", store = null, sessionId = null }) {
  const { data } = await llmJSON({
    task: "chat",
    schemaName: "mail_draft",
    store,
    sessionId,
    route: "mail",
    schema: {
      type: "object",
      properties: {
        to: { type: "string", description: "Email address if given, else the person's name" },
        subject: { type: "string" },
        body: { type: "string" }
      },
      required: ["to", "subject", "body"]
    },
    messages: [
      { role: "system", content: "Write a short, polite email draft from the user's instruction. Match the user's language (English or Hinglish). Do not invent facts. Sign off with no name." },
      { role: "user", content: String(instruction).slice(0, 1000) }
    ]
  });
  return {
    to: String(data.to || "").slice(0, 200),
    subject: String(data.subject || "").slice(0, 200),
    body: String(data.body || "").slice(0, 4000)
  };
}

/**
 * Answer a question using context the phone gathered on-device:
 *  kind = "screen" (text of the current screen), "recall" (past screen
 *  snippets with time + app), or "usage" (today's app usage minutes).
 */
export async function answerWithContext({ question = "", context = "", kind = "screen", store = null, sessionId = null }) {
  const q = String(question || "").trim().slice(0, 500);
  if (!q) {
    const err = new Error("question required");
    err.status = 400;
    throw err;
  }
  const guide = {
    screen: "The context is the visible text of the user's phone screen. Explain, summarise or answer about it.",
    recall: "The context is a list of things the user saw on their phone earlier (time · app · text). Answer what they are trying to remember; mention when and in which app. If it is not there, say so honestly.",
    usage: "The context is the user's phone app usage. Give a short, honest, kind coaching answer with the key numbers. No lecturing."
  }[kind] || "Answer using the context.";
  const result = await llmComplete({
    task: "chat",
    store,
    sessionId,
    route: "phone-context",
    maxTokens: 450,
    messages: [
      { role: "system", content: `You are Marcus, the user's personal phone assistant. Reply in short, friendly Hinglish (match the user's language). ${guide} Never repeat OTPs, passwords, card or account numbers.` },
      { role: "user", content: `Question: ${q}\n\nContext:\n${String(context || "(empty)").slice(0, 14000)}` }
    ]
  });
  return String(result.content || "").trim();
}
