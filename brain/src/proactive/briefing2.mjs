/**
 * MARCUS X — Briefing 2.0: deterministic facts + model polish.
 * Model na ho to bhi briefing milti hai (facts humesha sahi rehte hain).
 */
import { dailyBriefing } from "../assistant.mjs";
import { llmComplete, llmConfig, ModelUnavailable } from "../llm/index.mjs";

export async function dailyBriefing2(store, device, settings, { useModel = true } = {}) {
  const zone = settings?.timezone || "Asia/Kolkata";
  const base = await dailyBriefing(store, device, zone);
  if (!useModel || !llmConfig().enabled) return { text: base, modelUsed: false };

  try {
    const out = await llmComplete({
      task: "brief",
      route: "proactive",
      store,
      messages: [
        {
          role: "system",
          content:
            "You are MARCUS Turn the raw briefing into a short, warm, actionable morning brief in the user's language (Hindi/Hinglish/English). Max 5 lines. Never invent facts that are not in the briefing."
        },
        { role: "user", content: base }
      ],
      maxTokens: 400,
      temperature: 0.4,
      // The plain briefing below is a complete fallback; do not spend a second
      // request from the daily quota that chat shares.
      retryAttempts: 1
    });
    return { text: out.content.trim() || base, modelUsed: true };
  } catch (err) {
    if (!(err instanceof ModelUnavailable)) throw err;
    return { text: base, modelUsed: false };
  }
}
