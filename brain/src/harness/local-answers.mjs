/**
 * MARCUS Tier 1 — deterministic local facts (0 Brain tokens, 0 model calls).
 *
 * Time, date, weekday and live weather (free Open-Meteo, no key) are answered
 * without touching Arena. Compound requests are never hijacked — they go to
 * the LLM as before.
 */
import { getWeather } from "../skills/utility-skills.mjs";

const IST = "Asia/Kolkata";

export function istParts(now = new Date()) {
  const fmt = new Intl.DateTimeFormat("en-IN", {
    timeZone: IST, weekday: "long", year: "numeric", month: "long", day: "numeric",
    hour: "numeric", minute: "2-digit", hour12: true
  });
  const parts = Object.fromEntries(fmt.formatToParts(now).map((p) => [p.type, p.value]));
  return {
    weekday: parts.weekday, day: parts.day, month: parts.month, year: parts.year,
    hour: parts.hour, minute: parts.minute, period: parts.dayPeriod,
    time: `${parts.hour}:${parts.minute} ${parts.dayPeriod}`,
    date: `${parts.day} ${parts.month} ${parts.year}`
  };
}

/** Strict single-intent patterns — "weather batao aur email bhejo" falls through to the LLM. */
export function localIntent(goal = "") {
  const g = String(goal || "").trim().toLowerCase().replace(/[?!.]+$/g, "");
  if (!g || g.length > 120) return null;
  // Never hijack compound requests — e.g. "weather batao aur email bhejo".
  if (/\b(aur|and|then|also|bhi|saath|ke baad|phir)\b/.test(g)) return null;
  if (/\b(weather|mausam|temperature|tapman|garam|thanda|barish|rain)\b/.test(g) &&
      /^(?:[a-z ]{2,25}\s+ka\s+)?(?:aaj\s+)?(?:ka\s+)?(?:weather|mausam|temperature|tapman|barish|rain)\b|\b(?:weather|mausam)\s+(?:batao|bataiye|kaisa hai|kya hai|dikhao|check karo)\b|\bkitna\s+(?:garam|thanda)\s+hai\b/.test(g)) {
    return "weather";
  }
  if (/^(?:(?:abhi|kya|kitne|kitni|current|now|exact)\s+)?(?:baje|time|samay)\s*(?:kya hai|hua|bat ao|batao|bataiye|dikhao)?$|^(?:kitne\s+baje|kya\s+time|current\s+time|what\s+time\s+is\s+it|abhi\s+kitne\s+baje)\b/.test(g)) return "time";
  if (/^(?:(?:aaj|today)\s+(?:kaun\s+sa\s+din|kya\s+din|kya\s+tareekh|kitni\s+tareekh|date|day|ka\s+date|ka\s+din)|what\s+day\s+is\s+it)(?:\s+(?:hai|batao|bataiye|dikhao|kya))?$/.test(g)) return "day";
  if (/^(?:kal\s+(?:kaun\s+sa\s+din|kya\s+din|kya\s+hoga)|tomorrow'?s\s+day)(?:\s+(?:hai|batao|bataiye|hoga))?$/.test(g)) return "tomorrow";
  return null;
}

function cityOf(goal = "", env = {}) {
  const m = String(goal || "").match(/^([a-zA-Z ]{2,25})\s+ka\s+(?:aaj\s+)?(?:weather|mausam|temperature|tapman)/i);
  return (m?.[1] || "").trim() || env.JARVIS_DEFAULT_CITY || "Patna";
}

export async function localAnswer(goal, { now = new Date(), env = process.env, fetchImpl = globalThis.fetch } = {}) {
  const intent = localIntent(goal);
  if (!intent) return null;
  const p = istParts(now);
  if (intent === "time") return { kind: intent, text: `Sir, abhi IST ${p.time} hai (${p.date}, ${p.weekday}).`, tokens: 0, usd: 0 };
  if (intent === "day") return { kind: intent, text: `Sir, aaj ${p.weekday} hai — ${p.date} (IST).`, tokens: 0, usd: 0 };
  if (intent === "tomorrow") {
    const t = istParts(new Date(now.getTime() + 86_400_000));
    return { kind: intent, text: `Sir, kal ${t.weekday} hai (${t.date}).`, tokens: 0, usd: 0 };
  }
  // Live weather via free Open-Meteo — real data, no LLM tokens, no API key.
  const city = cityOf(goal, env);
  const w = await getWeather({ city, fetchImpl }).catch(() => null);
  if (!w || w.error) {
    return { kind: intent, text: `Sir, ${city} ka live mausam abhi fetch nahi ho paaya — Open-Meteo se data nahi mila. Pakka nahi bataunga.`, tokens: 0, usd: 0 };
  }
  return {
    kind: intent,
    text: `Sir, ${city} ka abhi ${w.temperature} (${w.condition.toLowerCase()}), feels like ${w.feels_like}, humidity ${w.humidity}. Aaj high ${w.today_high}, low ${w.today_low}. Live: Open-Meteo, 0 Brain tokens.`,
    tokens: 0, usd: 0
  };
}
