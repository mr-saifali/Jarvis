import { handlePersonaRequest, resolveOperatorProfile, stripWakeWord } from "./persona/marcus-persona.mjs";
import { executeNaturalSkill } from "./skills/natural-command.mjs";

/**
 * Answer-only requests never enter the device-action queue. Everything else returns
 * the wake-word-stripped prompt so the normal validated planner remains the gate.
 */
export async function handleDirectMarcusRequest(store, {
  prompt,
  settings,
  device = null,
  operator: operatorOverride = null,
  source = "user",
  deviceId = null,
  now = new Date()
}) {
  const cleanPrompt = stripWakeWord(prompt);
  const operator = resolveOperatorProfile(
    settings,
    operatorOverride || device?.operator_profile || null
  );
  const persona = handlePersonaRequest({ prompt, settings, device, operator, now });
  if (persona) {
    await store.addLog?.("info", "persona", `Answered a MARCUS persona request (${cleanPrompt.slice(0, 80)})`);
    return { ...persona, prompt: cleanPrompt };
  }
  if (!cleanPrompt) return null;

  const skill = await executeNaturalSkill(store, cleanPrompt, { source, deviceId });
  if (skill) {
    await store.addLog?.("info", "skills", `Answered natural skill: ${skill.skill}`);
    return { ...skill, prompt: cleanPrompt, operator };
  }
  return null;
}

export { stripWakeWord, resolveOperatorProfile };
