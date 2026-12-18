/**
 * JARVIS X — Task routing.
 * Deterministic planner hamesha pehle chalta hai; router sirf model wale kaam ka
 * task/tier decide karta hai. Koi model na ho to caller deterministic fallback leta hai.
 */
import { TASK_TIERS } from "./models.mjs";

const MEMORY_WRITE = /\b(yaad rakho|remember|bhool jao|forget|not .*(interest|preference|fact))\b/i;
const MEMORY_READ = /\b(yaad hai kya|what do you remember|do you remember|tumhe kya pata)\b/i;
const QUESTION = /^(what|when|where|why|how|who|which|kya|kaise|kaun|kab|kitna|kitne)\b/i;
const CHAT = /^(hi|hello|hey|namaste|namaskar|salaam|thanks|shukriya|thank you|acha|theek hai|ok\b|okay\b)/i;

export function classifyTask(prompt) {
  const text = String(prompt || "").trim();
  if (MEMORY_WRITE.test(text)) return "memory_write";
  if (MEMORY_READ.test(text)) return "memory_read";
  if (CHAT.test(text)) return "chat";
  if (QUESTION.test(text)) return "chat";
  return "plan";
}

export function isComplex(prompt) {
  const text = String(prompt || "").trim();
  const steps = text.split(/;|\b(?:and then|then|aur|phir|fir)\b/i).filter((s) => s.trim());
  return steps.length >= 3 || text.length > 220;
}

export function planTask(prompt) {
  return isComplex(prompt) ? "plan_hard" : "plan";
}

export function tierForTask(task) {
  return TASK_TIERS[task] || "smart";
}

/**
 * Model ka upayog karna chahiye ya nahi? Known/deterministic kaam ke liye false.
 * Ye function sirf cheap heuristic hai — final decision caller ke paas hai.
 */
export function suggestModelUse(prompt, deterministicPlan) {
  const task = classifyTask(prompt);
  if (task === "memory_read") return { task, tier: "fast", use: true };
  if (task === "memory_write") return { task, tier: "smart", use: true };
  if (task === "chat") return { task, tier: "smart", use: true };
  const fallbackIntent = deterministicPlan?.actions?.some(
    (a) => a.label?.startsWith("Execute intent:")
  );
  if (fallbackIntent) return { task: planTask(prompt), tier: planTask(prompt) === "plan_hard" ? "frontier" : "smart", use: true };
  const compound = /;|\b(?:and then|then|aur|phir|fir)\b/i.test(prompt);
  if (compound) return { task: planTask(prompt), tier: planTask(prompt) === "plan_hard" ? "frontier" : "smart", use: true };
  return { task: null, tier: null, use: false };
}
