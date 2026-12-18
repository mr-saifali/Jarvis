import { createRequire } from "node:module";

const require = createRequire(import.meta.url);
// One catalog feeds the Brain API and the Android assets (android/app build.gradle.kts).
const catalog = require("../../shared/abilities.json");

export const ABILITY_STATUSES = new Set(["ready", "limited", "api", "setup"]);

export function listAbilities({ category = null, status = null, query = "" } = {}) {
  const needle = String(query || "").trim().toLowerCase();
  return catalog.filter((ability) => {
    if (category && ability.category !== category) return false;
    if (status && ability.status !== status) return false;
    if (!needle) return true;
    return [ability.id, ability.name, ability.category, ability.description, ability.details,
      ...(ability.examples || []), ...(ability.requirements || [])]
      .join(" ").toLowerCase().includes(needle);
  });
}

export function abilitySummary() {
  const categories = {};
  const statuses = {};
  for (const ability of catalog) {
    categories[ability.category] = (categories[ability.category] || 0) + 1;
    statuses[ability.status] = (statuses[ability.status] || 0) + 1;
  }
  return {
    total: catalog.length,
    categories,
    statuses,
    voiceCommands: catalog.filter((ability) => ability.voice).length,
    sensitive: catalog.filter((ability) => ability.sensitive).length
  };
}

export function getAbility(id) {
  return catalog.find((ability) => ability.id === id) || null;
}

export function validateAbilityCatalog(entries = catalog) {
  const ids = new Set();
  const errors = [];
  for (const [index, ability] of entries.entries()) {
    const at = `Ability ${index + 1}`;
    if (!ability || typeof ability !== "object") {
      errors.push(`${at}: expected an object`);
      continue;
    }
    for (const field of ["id", "name", "category", "description", "details", "status", "execution"]) {
      if (typeof ability[field] !== "string" || !ability[field].trim()) errors.push(`${at}: ${field} is required`);
    }
    if (ids.has(ability.id)) errors.push(`${at}: duplicate id ${ability.id}`);
    ids.add(ability.id);
    if (!ABILITY_STATUSES.has(ability.status)) errors.push(`${at}: invalid status ${ability.status}`);
    if (!Array.isArray(ability.examples) || ability.examples.length === 0) errors.push(`${at}: at least one example is required`);
    if (!Array.isArray(ability.requirements) || !Array.isArray(ability.requirementKeys)) errors.push(`${at}: requirements must be arrays`);
    if (typeof ability.voice !== "boolean" || typeof ability.sensitive !== "boolean") errors.push(`${at}: voice and sensitive must be booleans`);
    if (ability.status === "setup" && ability.execution === "On-phone") errors.push(`${at}: setup abilities cannot be presented as ready on-phone features`);
  }
  return errors;
}

export { catalog as ABILITY_CATALOG };
