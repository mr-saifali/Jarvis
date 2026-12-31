/**
 * MARCUS Harness — self-verification and self-repair helpers.
 *
 * Deterministic checks never need a paid model. An optional model critic pass
 * (JARVIS_AGENT_CRITIC=true) audits the draft reply against actual tool
 * results, and always goes through the same spending guard + provider chain.
 * Nothing here claims an action succeeded without evidence from a tool result.
 */
import { modelTurn } from "./providers.mjs";

const FAILURE_RE = /^(error|refused|not saved|user did not allow|not run|could not|accessibility off|unknown tool|no browser)/i;

const CLAIM_GROUPS = [
  {
    kind: "sent",
    tools: new Set(["send_sms", "send_whatsapp", "gmail_send", "schedule_message", "reply_notification"]),
    re: /\b(bhej diya|bheja diya|message bheja|sms bheja|whatsapp bheja|email bhej|mail bhej|sent|message gaya|delivered)\b/i
  },
  {
    kind: "call",
    tools: new Set(["call_contact"]),
    re: /\b(call lagaya|call kiya|call connect|called|dial kiya)\b/i
  },
  {
    kind: "click",
    tools: new Set(["tap", "browser_click", "browser_check", "browser_press"]),
    re: /\b(tap kiya|click kiya|clicked|tapped|button dabaya|select kiya|check kiya)\b/i
  },
  {
    kind: "typed",
    tools: new Set(["type_text", "browser_fill"]),
    re: /\b(type kiya|likh diya|typed|filled)\b/i
  },
  {
    kind: "navigated",
    tools: new Set(["open_app", "open_url", "navigate", "browser_navigate", "browser_back", "browser_forward", "browser_reload", "browser_tabs"]),
    re: /\b(khol diya|khola|opened|navigated|back kiya|reload kiya)\b/i
  },
  {
    kind: "memory",
    tools: new Set(["remember"]),
    re: /\b(yaad rakh liya|memory me save|saved to memory|remember kar liya)\b/i
  },
  // Money-action claims: require a *confirmed* tool acknowledgement, never a
  // pending handoff or "waiting_user" result. No claim of revenue without proof.
  {
    kind: "invoice",
    tools: new Set(["create_invoice", "invoice_create", "browser_submit", "notion_create", "gmail_send", "schedule_message"]),
    re: /\b(invoice\s*(?:ban|bhej|generate|create|mil|ready)|bill\s*(?:bana|bhej|generate)|invoice\s+(?:created|sent))\b/i,
    strict: true
  },
  {
    kind: "payment",
    tools: new Set(["create_payment_link", "payment_link", "upi_link", "razorpay_link", "stripe_link"]),
    re: /\b(payment\s*(?:link|mil|collect|receive|received)|upi\s*link|paisa\s*mil|paise\s*mil|paid\s*(?:ho|mil)|payment\s+received)\b/i,
    strict: true
  },
  {
    kind: "booking",
    tools: new Set(["calendar_create", "book_meeting", "schedule_event", "gmail_send", "browser_submit"]),
    re: /\b(book(?:ing)?\s*(?:ho|hua|gaya|confirm)|meeting\s*(?:set|book|confirm)|appointment\s*(?:set|book)|slot\s*book)\b/i,
    strict: true
  },
  {
    kind: "lead",
    tools: new Set(["lead_add", "crm_save", "notion_create", "remember", "browser_workflow"]),
    re: /\b(lead\s*(?:save|add|mil|gaya)|client\s*(?:save|add|mil)|crm\s*me\s*save)\b/i,
    strict: true
  },
  {
    kind: "publish",
    tools: new Set(["social_post", "publish_post", "browser_submit", "gmail_send", "github_push", "github_pr"]),
    re: /\b(post\s*publish|publish\s*kiya|upload\s*kiya|post\s*gaya|live\s*ho\s*gaya)\b/i,
    strict: true
  }
];

const UNCONFIRMED_RESULT_RE = /\b(not confirmed|waiting_user|approval|allow required|pending|handoff|refused|failed|error)\b/i;

const SECRET_PATTERNS = [
  /\b(?:\d[ -]*?){13,19}\b/g,                 // card / long account number
  /\b\d{4}[ -]?\d{4}[ -]?\d{4}[ -]?\d{4}\b/g, // grouped card number
  /\b(otp|password|passcode|pin|cvv)\s*[:=]\s*\S+/gi
];

/** Map tool call ids to { name, output, ok } from the harness transcript. */
export function toolEvidence(transcript = []) {
  const calls = new Map();
  for (const t of transcript) {
    if (t.role === "assistant") {
      for (const c of t.calls || []) calls.set(c.id, { name: c.name, output: "" });
    } else if (t.role === "tool") {
      for (const r of t.results || []) {
        const hit = calls.get(r.id) || { name: r.name || "phone", output: "" };
        hit.output = String(r.output ?? "").slice(0, 8000);
        hit.ok = !FAILURE_RE.test(hit.output.trim());
        calls.set(r.id, hit);
      }
    }
  }
  return [...calls.values()];
}

/** Deterministic honesty check on a draft reply. Returns a corrected reply + issues. */
export function verifyReply({ reply = "", transcript = [], state = {} } = {}) {
  const issues = [];
  let text = String(reply || "").trim();
  const evidence = toolEvidence(transcript);
  const seen = new Set();

  for (const group of CLAIM_GROUPS) {
    if (!group.re.test(text)) continue;
    const ok = evidence.some((e) =>
      e.ok && group.tools.has(e.name) &&
      (!group.strict || !UNCONFIRMED_RESULT_RE.test(e.output || ""))
    );
    if (!ok && !seen.has(group.kind)) {
      seen.add(group.kind);
      issues.push(`unverified_${group.kind}`);
    }
  }

  for (const re of SECRET_PATTERNS) {
    if (re.test(text)) {
      issues.push("secret_in_reply");
      text = text.replace(re, "[redacted]");
      re.lastIndex = 0;
    }
  }

  // Highest-risk claims (send/call) get an explicit honest caveat when unproven.
  const risky = issues.filter((i) => i.startsWith("unverified_"));
  if (risky.length) {
    text = `${text}\n\nNote: is action ki confirmation tool se verify nahi ho paayi — phone par check kar lena.`;
  }
  return { ok: issues.length === 0, issues, reply: text, evidenceCount: evidence.length, repairs: Number(state?.repairs || 0) };
}

const CRITIC_SYSTEM = `You are MARCUS's strict fact-checker. You receive a draft reply and the real tool calls/results from an agent run.
Return ONLY a JSON object: {"reply":"...","unverified":["..."]}.
Rules:
- Delete or soften any claim of a sent message, call, booking, payment, save, click or page change that is NOT confirmed by a successful tool result.
- Never invent facts, numbers, times or confirmations; never repeat passwords, OTPs, PINs or card numbers.
- Keep the corrected reply short (1-3 sentences) in the same language/style as the draft (Hinglish if Hinglish).
- Do not call tools or claim new actions.`;

/** Optional second-pass model critique; fails open to deterministic verification. */
export async function criticPass({ draft, transcript, env = process.env, language = "Hinglish" }) {
  if (String(env.JARVIS_AGENT_CRITIC || "").toLowerCase() !== "true") {
    return { enabled: false, used: false };
  }
  const audit = JSON.stringify({
    language,
    draft: String(draft || "").slice(0, 3000),
    toolResults: toolEvidence(transcript).map((e) => ({ name: e.name, ok: e.ok, output: e.output.slice(0, 1200) })).slice(-30)
  }).slice(0, 24_000);
  try {
    const turn = await modelTurn({
      system: CRITIC_SYSTEM,
      transcript: [{ role: "user", text: audit }],
      tools: [],
      maxTokens: 600,
      env,
      timeoutMs: 25_000
    });
    const raw = String(turn.text || "").replace(/^```(?:json)?/i, "").replace(/```$/, "").trim();
    const start = raw.indexOf("{");
    const end = raw.lastIndexOf("}");
    if (start < 0 || end <= start) return { enabled: true, used: false, reason: "CRITIC_NO_JSON" };
    const parsed = JSON.parse(raw.slice(start, end + 1));
    if (typeof parsed.reply !== "string" || !parsed.reply.trim()) return { enabled: true, used: false, reason: "CRITIC_EMPTY_REPLY" };
    return {
      enabled: true,
      used: true,
      model: `${turn.provider}/${turn.model}`,
      reply: parsed.reply.trim().slice(0, 2000),
      unverified: Array.isArray(parsed.unverified) ? parsed.unverified.map(String).slice(0, 8) : []
    };
  } catch (err) {
    return { enabled: true, used: false, reason: String(err.code || err.message || "CRITIC_FAILED").slice(0, 120) };
  }
}

/** Suggest an alternate approach once a step fails; prevents blind retries. */
export function repairHint(toolName, output, failures = 0) {
  const text = String(output || "");
  const attempt = Math.min(3, Math.max(1, failures));
  if (attempt >= 3) return `Step "${toolName}" failed 3 times. Stop retrying it — try a different tool, ask the user, or report honestly what could not be done.`;
  if (/password|otp|pin|refused/i.test(text)) {
    return `Security refusal on "${toolName}". Do not retry that input. Ask the user to finish that step themselves on the phone.`;
  }
  if (/accessibility off|browser not open|not configured|permission/i.test(text)) {
    return `"${toolName}" is unavailable on this device. Do not repeat it blindly; use a different route (e.g. web_search / read_web_page, or tell the user which setting to enable).`;
  }
  if (/^tool error|failed|could not|not found/i.test(text.trim())) {
    return `"${toolName}" failed: ${text.slice(0, 180)}. Attempt ${attempt}/3 — change approach: read the current screen/DOM with a read tool first, try a different index or URL, or use a deep link / web search instead of repeating the same call.`;
  }
  return "";
}
