/**
 * MARCUS X — Memory extraction.
 * Model available ho to Opus facts nikalta hai; warna deterministic patterns.
 * Kabhi bhi poori user text seedha memory nahi banti — facts extract hote hain.
 */
import { llmJSON, ModelUnavailable } from "../llm/index.mjs";

const PREFIX = /^(?:yaad rakho|yaad rakhna|remember|note that|take note)\s*[:,-]?\s*/i;

export function stripMemoryPrefix(text) {
  return String(text || "").replace(PREFIX, "").trim();
}

export function hasMemoryPrefix(text) {
  return PREFIX.test(String(text || "").trim());
}

const FACT_PATTERNS = [
  { re: /^(?:meri|mera|mere)\s+(.+?)\s+(?:hai|hai|han|hain)$/i, kind: "fact" },
  { re: /^my\s+(.+?)\s+is\s+(.+)$/i, kind: "fact" },
  { re: /^(?:mujhe|i)\s+(.+?)\s+pasand\s+(?:hai|hain)$/i, kind: "preference" },
  { re: /^(?:mera|meri)\s+(.+?)\s+(birthday|janmdin|otaqus)\s+(?:hai|hain)?\s*(.*)$/i, kind: "event" }
];

export function extractFactsDeterministic(text) {
  const clean = stripMemoryPrefix(text);
  if (!clean) return [];
  const facts = [];

  for (const { re, kind } of FACT_PATTERNS) {
    const m = clean.match(re);
    if (m) {
      const value = (m[2] || m[1] || "").trim();
      if (value) facts.push({ kind, text: clean.charAt(0).toUpperCase() + clean.slice(1), salience: 0.8 });
      break;
    }
  }

  if (!facts.length) {
    // Explicit "yaad rakho: X" — poora clause ek fact hai.
    if (hasMemoryPrefix(text) && clean.length <= 300) {
      facts.push({ kind: "fact", text: clean.charAt(0).toUpperCase() + clean.slice(1), salience: 0.7 });
    }
  }
  return facts.slice(0, 5);
}

const EXTRACT_SCHEMA = {
  type: "object",
  required: ["facts"],
  properties: {
    facts: {
      type: "array",
      items: {
        type: "object",
        required: ["text"],
        properties: {
          kind: { type: "string", enum: ["fact", "event", "preference", "person"] },
          text: { type: "string" },
          salience: { type: "number" }
        }
      }
    }
  }
};

export async function extractFactsWithModel(text, { store = null } = {}) {
  const result = await llmJSON({
    task: "memory_extract",
    route: "memory",
    store,
    schema: EXTRACT_SCHEMA,
    schemaName: "facts",
    messages: [
      {
        role: "system",
        content:
          "You extract durable personal facts from the user's message. Only facts worth remembering long-term: preferences, people, commitments, recurring events, important dates, identities. Ignore greetings, one-off commands and transient state. If nothing is worth remembering, return an empty facts array. Keep each fact short and self-contained."
      },
      { role: "user", content: text }
    ]
  });
  const facts = Array.isArray(result.data?.facts) ? result.data.facts : [];
  return facts
    .filter((f) => f && typeof f.text === "string" && f.text.trim())
    .map((f) => ({
      kind: ["fact", "event", "preference", "person"].includes(f.kind) ? f.kind : "fact",
      text: f.text.trim().slice(0, 500),
      salience: Math.max(0.1, Math.min(1, Number(f.salience) || 0.6))
    }))
    .slice(0, 5);
}

export async function extractFacts(text, { store = null, allowModel = true } = {}) {
  if (allowModel) {
    try {
      const facts = await extractFactsWithModel(text, { store });
      if (facts.length) return facts;
    } catch (err) {
      if (!(err instanceof ModelUnavailable)) throw err;
      // Model unavailable → deterministic fallback.
    }
  }
  return extractFactsDeterministic(text);
}
