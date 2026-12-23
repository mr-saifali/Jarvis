/**
 * Per-message prompt budget.
 *
 * Every chat message used to carry the same package: the full persona, the
 * operator block, a memory block and six turns of history. Most messages cannot
 * use most of that — a "thanks" does not need memories, and a fresh question
 * rarely needs the conversation so far. The decision here is deterministic and
 * free (no extra model request): it only reads the user's own words.
 */

const FOLLOW_UP_CUES = [
  "aur ", " aur", "to ", "toh ", "phir", "fir ", "uska", "uski", "usme", "usko", "usse",
  "iska", "iski", "isme", "isko", "wahi", "same", "above", "pichhle", "matlab", "iske",
  "yeh ", "woh ", "continue", "aage", "aur batao", "what about"
];

const PERSONAL_CUES = [
  "mera", "meri", "mere", "mujhe", "mujhko", "main ", " mai ", "yaad", "remember",
  "about me", "mere baare", "my ", "maine", "apna", "apni"
];

const ACTION_CUES = [
  "khol", "open ", "band ", "band kar", "chala", "bajao", "play ", "lagao", "set ",
  "alarm", "timer", "call ", "phone kar", "sms", "message bhej", "msg bhej", "wifi",
  "bluetooth", "torch", "flashlight", "screenshot", "volume", "notification", "dnd",
  "silent", "install", "uninstall", "download", "kaat", "lite band"
];

// A message this short is treated as small talk unless it names a personal fact
// or a phone action.
const TRIVIAL_WORDS = 4;
// Only a very short message is assumed to be talking about the previous turn;
// a five-word question like "AutoCAD ke baare me batao" is a new topic.
const SHORT_WORDS = 3;

export function planPrompt({ text = "", allowPhoneAction = false } = {}) {
  const raw = String(text || "").trim();
  const lower = ` ${raw.toLowerCase()} `;
  const words = raw.split(/\s+/).filter(Boolean);
  const has = (cues) => cues.some((cue) => lower.includes(cue));

  const personal = has(PERSONAL_CUES);
  const actionish = has(ACTION_CUES);
  const continuation = has(FOLLOW_UP_CUES);
  const followUp = continuation || (words.length > 0 && words.length <= SHORT_WORDS);
  // "iska matlab kya hai" is short but it is about the last turn, not small talk.
  const trivial = words.length > 0 && words.length <= TRIVIAL_WORDS && !personal && !actionish && !continuation;

  return {
    persona: trivial ? "micro" : "full",
    // Small talk gets no operator block either: "my lord" is already in the text.
    operatorLine: !trivial,
    historyTurns: trivial ? 0 : followUp ? 6 : 2,
    // Memories only when the message is about the user; otherwise they are dead weight.
    memory: personal ? { limit: 3, maxChars: 400 } : null,
    tools: Boolean(allowPhoneAction),
    reason: trivial ? "short message" : followUp ? "follow-up" : "standalone question"
  };
}
