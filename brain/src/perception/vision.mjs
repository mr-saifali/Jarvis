/**
 * MARCUS X — Perception: screenshot/photo ko structured screen-state me badlo.
 * Vision requires an explicit model route, separate vision opt-in, and spending
 * authorization. No implicit vision model or silent paid fallback is used.
 */
import crypto from "node:crypto";
import { llmJSON, llmConfig, ModelUnavailable } from "../llm/index.mjs";

export const SCREEN_SCHEMA = {
  type: "object",
  required: ["app", "elements"],
  properties: {
    app: { type: "string" },
    activity: { type: "string" },
    text: { type: "string" },
    elements: {
      type: "array",
      items: {
        type: "object",
        required: ["label"],
        properties: {
          label: { type: "string" },
          role: { type: "string", enum: ["button", "input", "text", "image", "checkbox", "other"] },
          bounds: { type: "string" }
        }
      }
    },
    confidence: { type: "number" }
  }
};

export function screenHash(imageBase64) {
  return crypto.createHash("sha256").update(String(imageBase64 || "")).digest("hex").slice(0, 16);
}

export function toDataUrl(imageBase64, mimeType = "image/jpeg") {
  const raw = String(imageBase64 || "");
  if (/^https?:\/\//i.test(raw)) return raw;
  return `data:${mimeType};base64,${raw.replace(/^data:[^;]+;base64,/, "")}`;
}

export async function describeScreen({ imageBase64 = null, imageUrl = null, prompt = "Describe this screen.", store = null, sessionId = null }) {
  if (!imageBase64 && !imageUrl) throw Object.assign(new Error("imageBase64 or imageUrl is required."), { status: 400 });
  if (!llmConfig().enabled) throw new ModelUnavailable("No vision model configured.");

  const url = imageUrl || toDataUrl(imageBase64);
  const { data } = await llmJSON({
    task: "vision",
    route: "perception",
    store,
    sessionId,
    schema: SCREEN_SCHEMA,
    schemaName: "screen",
    messages: [
      {
        role: "system",
        content:
          "You read phone screenshots for a personal agent. Return a structured description: app name, visible text, and interactive elements with roles. Never invent elements you cannot see. If the screen is a lock screen or secure/blank screen, say so in text and return empty elements."
      },
      {
        role: "user",
        content: [
          { type: "text", text: prompt },
          { type: "image_url", image_url: { url } }
        ]
      }
    ],
    maxTokens: 900,
    temperature: 0.1
  });
  return parseScreenState(data);
}

export function parseScreenState(data) {
  if (!data || typeof data !== "object") return null;
  const elements = Array.isArray(data.elements) ? data.elements : [];
  return {
    app: typeof data.app === "string" ? data.app.slice(0, 120) : "unknown",
    activity: typeof data.activity === "string" ? data.activity.slice(0, 160) : "",
    text: typeof data.text === "string" ? data.text.slice(0, 4000) : "",
    elements: elements
      .filter((e) => e && typeof e.label === "string" && e.label.trim())
      .map((e) => ({
        label: e.label.trim().slice(0, 120),
        role: ["button", "input", "text", "image", "checkbox", "other"].includes(e.role) ? e.role : "other",
        bounds: typeof e.bounds === "string" ? e.bounds.slice(0, 40) : ""
      }))
      .slice(0, 60),
    confidence: Math.max(0, Math.min(1, Number(data.confidence) || 0.7)),
    locked: /lock|secure|blank|black/i.test(`${data.app || ""} ${data.text || ""}`)
  };
}

/** Screen state ka short summary (fast model). */
export async function summarizeScreen(screenState, { store = null, sessionId = null } = {}) {
  if (!screenState?.text && !screenState?.elements?.length) return "Screen is empty or unreadable.";
  if (!llmConfig().enabled) {
    return `${screenState.app}: ${screenState.text.slice(0, 300)}`;
  }
  try {
    const { llmComplete } = await import("../llm/index.mjs");
    const out = await llmComplete({
      task: "extract",
      route: "perception",
      store,
      sessionId,
      messages: [
        {
          role: "system",
          content: "Summarize this phone screen state in 1-3 short sentences for the user. Same language as the content. No invented facts."
        },
        { role: "user", content: JSON.stringify(screenState).slice(0, 4000) }
      ],
      maxTokens: 250,
      temperature: 0.3
    });
    return out.content.trim();
  } catch (error) {
    if (error instanceof ModelUnavailable) {
      return `${screenState.app}: ${screenState.text.slice(0, 300)} (local extract; model unavailable)`;
    }
    throw error;
  }
}
