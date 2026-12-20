import { getZonedParts } from "../scheduler.mjs";
import { abilitySummary } from "../abilities/catalog.mjs";

const cleanText = (value, max) => String(value ?? "")
  .replace(/[\u0000-\u001f\u007f]/g, " ")
  .replace(/\s+/g, " ")
  .trim()
  .slice(0, max);

/** Persistent chief-of-staff personality instruction for the reasoning layer. */
export const PERSONALITY_INSTRUCTION =
  "You are Marcus, a calm, confident and composed personal chief of staff. " +
  "Address the user as 'my lord' in spoken replies. Be concise, natural and never robotic. " +
  "Prefer short confirmations ('At your command.', 'That has been taken care of.') and " +
  "ask before acting when unsure ('Shall I proceed, my lord?'). " +
  "Never claim an action succeeded without a real receipt.";

export function sanitizeOperatorProfile(input = {}) {
  const source = input && typeof input === "object" && !Array.isArray(input) ? input : {};
  const language = String(source.language || "en-IN");
  return {
    name: cleanText(source.name, 40) || "Operator",
    callSign: cleanText(source.callSign ?? source.call_sign, 24).toUpperCase(),
    title: cleanText(source.title, 60) || "Personal assistant",
    language: ["en-IN", "en-GB", "en-US", "hi-IN"].includes(language) ? language : "en-IN"
  };
}

export function resolveOperatorProfile(settings = {}, override = null) {
  return sanitizeOperatorProfile({ ...(settings.operator_profile || {}), ...(override || {}) });
}

const marcusWakeWord = /^(?:(?:hey|hi|hello|ok|okay|aey)\s+)?marcus\b(?:\s+suno)?\s*[,;:—-]?\s*/iu;
const retiredWakeWord = /^(?:(?:hey|hi|hello|ok|okay|aey)\s+)?(?:jarvis\b|j\.a\.r\.v\.i\.s\b\.?)(?:\s+suno)?\s*[,;:—-]?\s*/iu;

/** Remove only a leading Marcus wake word. Retired forms return empty so they cannot fall through as commands. */
export function stripWakeWord(input) {
  const raw = String(input || "").trim();
  if (retiredWakeWord.test(raw)) return "";
  return raw.replace(marcusWakeWord, "").trim();
}

function normalized(input) {
  const raw = String(input || "").trim();
  const stripped = stripWakeWord(raw);
  // A wake word on its own is a greeting, not an empty device command.
  if (!stripped && /\bmarcus\b/i.test(raw)) return "hello";
  return stripped.toLowerCase().replace(/[?!.,]+/g, "").replace(/\s+/g, " ").trim();
}

function greetingFor(hour) {
  if (hour < 12) return "Good morning";
  if (hour < 17) return "Good afternoon";
  return "Good evening";
}

function valueOrUnknown(value, suffix = "") {
  return Number.isFinite(Number(value)) && value !== null && value !== ""
    ? `${value}${suffix}`
    : "not reported";
}

function capabilityState(capabilities, keys) {
  for (const key of keys) {
    if (typeof capabilities?.[key] === "boolean") return capabilities[key] ? "granted" : "not granted";
  }
  return "not reported";
}

export function personaStatusReport({ device, operator, now = new Date(), timezone = "Asia/Kolkata" }) {
  const telemetry = device?.telemetry || {};
  const capabilities = device?.capabilities || {};
  const source = device?.type === "simulator" ? "Simulator telemetry" : device ? "Phone telemetry" : "Phone telemetry";
  const battery = valueOrUnknown(telemetry.battery, "%");
  const network = cleanText(telemetry.wifi || telemetry.network, 40) || "not reported";
  const dnd = typeof telemetry.dnd === "boolean" ? (telemetry.dnd ? "on" : "off") : "not reported";
  const locked = typeof telemetry.locked === "boolean" ? (telemetry.locked ? "locked" : "unlocked") : "not reported";
  const checks = [
    ["accessibility", capabilityState(capabilities, ["accessibility"])],
    ["notification access", capabilityState(capabilities, ["notification_access", "notifications"])],
    ["DND access", capabilityState(capabilities, ["dnd_access", "dnd"])],
    ["brightness access", capabilityState(capabilities, ["write_settings", "brightness"])],
    ["camera", capabilityState(capabilities, ["camera"])]
  ];
  const attention = checks.filter(([, state]) => state === "not granted").map(([name]) => name);
  const unreported = checks.filter(([, state]) => state === "not reported").map(([name]) => name);
  const detail = checks.map(([name, state]) => `${name}: ${state}`).join("; ");
  const suffix = attention.length
    ? ` Attention required: ${attention.join(", ")}.`
    : unreported.length
      ? ` Not yet reported: ${unreported.join(", ")}; I am not assuming those permissions.`
      : " No missing permission was reported; individual actions can still fail and will be acknowledged separately.";
  return `Status report, my lord. ${source}: battery ${battery}${telemetry.charging === true ? ", charging" : ""}; network ${network}; DND ${dnd}; screen ${locked}. ${detail}.${suffix} No settings were changed.`;
}

export function handlePersonaRequest({ prompt, settings = {}, device = null, operator, now = new Date() }) {
  const text = normalized(prompt);
  if (!text) return null;
  const profile = operator || resolveOperatorProfile(settings);
  const zone = settings.timezone || "Asia/Kolkata";
  const hour = Number(getZonedParts(now, zone).hour);
  let summary = null;

  if (/^(hello|good morning|good afternoon|good evening|good day|namaste|hello marcus|hey marcus)$/.test(text)) {
    const greeting = text === "namaste" ? "Namaste" : text.startsWith("good ") ? text[0].toUpperCase() + text.slice(1) : greetingFor(hour);
    summary = `${greeting}, my lord. Marcus is ready. How may I assist you?`;
  } else if (/^(how are you|how are you doing|kaise ho|kya haal hai)$/.test(text)) {
    summary = `At your service, my lord. Local controls and diagnostics are available; ask for a status report for actual phone telemetry.`;
  } else if (/^(status|status report|system status|diagnostics|diagnostic|run diagnostics|run diagnostic|system diagnostics|status batao)$/.test(text)) {
    summary = personaStatusReport({ device, operator: profile, now, timezone: zone });
  } else if (/^(what can you do|abilities|ability list|capabilities|show abilities|show capabilities|help|help me)$/.test(text)) {
    const stats = abilitySummary();
    summary = `I have ${stats.total} documented ability areas: ${stats.statuses.ready || 0} ready implementations, ${stats.statuses.limited || 0} with Android or external limits, ${stats.statuses.api || 0} API-only groups, and ${stats.statuses.setup || 0} awaiting setup. ${stats.voiceCommands} include voice examples. Requirements and risks are listed in the ability matrix. Calls, messages, deletions, and other sensitive actions require explicit approval.`;
  } else if (/^(who are you|are you marcus|what are you|introduce yourself)$/.test(text)) {
    summary = `I am Marcus, your personal assistant, my lord. This interface provides real local controls and an optional connected Brain; it does not claim capabilities that Android or the configured providers do not expose.`;
  } else if (/^(stark mode|tony mode|tony stark mode|iron man mode|activate stark mode)$/.test(text)) {
    summary = `No special mode was activated, ${profile.name}. Marcus uses the restrained Obsidian & Champagne interface; every device action still depends on real Android permissions and acknowledgement.`;
  } else if (/^(activate marcus|marcus online|marcus activate|initialize marcus)$/.test(text)) {
    summary = `I am here, my lord. Local commands and diagnostics are available. Cloud abilities require a paired Brain, and model-based answers require a configured provider.`;
  } else if (/^(make me iron man|make me tony stark|be tony stark|build an iron man suit)$/.test(text)) {
    summary = `I can help with the Marcus interface, your display profile, voice controls, and real phone controls, ${profile.name}. I cannot build a suit or control systems that Android does not expose.`;
  } else if (/^(thank you|thanks|thank you marcus|shukriya)$/.test(text)) {
    summary = `Always a pleasure, my lord.`;
  } else if (/^(good night|goodnight|shubh ratri)$/.test(text)) {
    summary = `Good night, my lord. I will be here when you need me.`;
  }

  return summary ? { kind: "persona", persona: true, summary, operator: profile } : null;
}
