/**
 * MARCUS X — Proactive engine: goals, nudges, briefing.
 */
import { generateNudges, deliverNudges, createGoal, candidateNudges } from "./goals.mjs";
import { dailyBriefing2 } from "./briefing2.mjs";

export async function tickProactive(store, now = new Date()) {
  const settings = await store.getSettings();
  if (settings.proactive?.enabled === false) return { skipped: "disabled", nudges: 0 };

  const nudges = await generateNudges(store, { now });
  const delivered = nudges.length ? await deliverNudges(store, nudges) : [];
  return { nudges: nudges.length, delivered };
}

export { generateNudges, deliverNudges, createGoal, candidateNudges, dailyBriefing2 };
