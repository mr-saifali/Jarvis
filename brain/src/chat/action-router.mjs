/**
 * J.A.R.V.I.S. — Action Router
 * Chat message se intent detect karo → Execute karo (sirf jawab nahi!)
 *
 * Flow:
 * 1. User: "Torch on karo" → Detect ACTION intent → Execute on phone
 * 2. User: "Torch kya hai?" → Detect QUESTION intent → Answer via LLM
 * 3. User: "Torch on karo aur brightness 80% karo" → Multiple actions → Execute all
 */

import { dispatchCommand } from "../engine.mjs";
import { llmConfig, llmJSON } from "../llm/index.mjs";

// Action keywords — ye words dikhe toh command hai, question nahi
const ACTION_KEYWORDS = {
  // Phone control
  torch: ["torch on", "flashlight on", "flashlight chalu", "torch chalu", "light on"],
  torch_off: ["torch off", "flashlight off", "flashlight band", "torch band"],
  dnd_on: ["dnd on", "do not disturb on", "dnd chalu", "silent mode on"],
  dnd_off: ["dnd off", "do not disturb off", "dnd band"],
  brightness: ["brightness", "screen light", "brightness set", "brightness badhao", "brightness kam"],
  volume: ["volume", "awaz", "sound set", "volume up", "volume down", "volume badhao"],
  screenshot: ["screenshot", "screen shot", "screenshot le", "screen capture"],
  lock: ["lock the screen", "screen lock", "phone lock", "lock karo"],
  unlock: ["unlock", "screen unlock"],
  ring: ["ring my phone", "phone ring", "ring karo", "find my phone", "phone dhundo"],
  alarm: ["alarm set", "alarm lagao", "set alarm", "alarm banao", "wake me up"],
  timer: ["timer set", "timer lagao", "set timer", "countdown"],
  
  // Apps
  open_app: ["open", "launch", "kholo", "chalu karo", "start"],
  close_app: ["close", "band karo", "quit"],
  
  // Messaging
  send_whatsapp: ["whatsapp message", "whatsapp bhejo", "whatsapp pe message", "send whatsapp"],
  send_sms: ["send sms", "sms bhejo", "text message", "message bhejo"],
  make_call: ["call karo", "phone karo", "call mom", "call dad", "phone lagao", "call "],
  
  // Media
  play_music: ["play music", "music chalu", "gaana chalao", "play song", "music play"],
  pause_music: ["pause music", "music band", "rok do", "pause karo"],
  next_song: ["next song", "agla gaana", "next track"],
  prev_song: ["previous song", "pichla gaana", "previous track"],
  
  // Navigation
  navigate: ["navigate", "direction", "rasta batao", "map pe", "take me to", "go to"],
  youtube: ["youtube pe", "youtube search", "youtube chalao", "play on youtube", "youtube video"],
  
  // Schedules
  schedule: ["schedule", "remind me", "yaad dilana", "remind", "set reminder", "yaad rakhna"],
  
  // Smart home (future)
  smart_home: ["lights on", "lights off", "ac on", "ac off", "fan on"],
};

// Question indicators — ye dikhe toh question hai
const QUESTION_INDICATORS = [
  "kya hai", "kya hai?", "what is", "what's", "kaise", "kaisa", "kaisi", "how", "kyun", "kyun ki", "why",
  "kab", "when", "kitna", "kitni", "how much", "kitne", "kaun", "kaunsa", "who", "kahan", "where",
  "batao", "batado", "tell me", "explain", "samjhao", "samjha do", "describe", "define",
  "?", "kya tum", "kya aap", "can you tell", "do you know", "mujhe batao",
  "weather kaisa", "haal kaisa", "kaise ho", "what's the", "ka status"
];

/**
 * Detect karo ki message ACTION hai ya QUESTION
 */
export function detectIntent(message) {
  const lower = message.toLowerCase().trim();

  // Check for question indicators first
  const isQuestion = QUESTION_INDICATORS.some(indicator => lower.includes(indicator));

  // Check for action keywords
  const detectedActions = [];
  for (const [action, keywords] of Object.entries(ACTION_KEYWORDS)) {
    for (const keyword of keywords) {
      if (lower.includes(keyword)) {
        detectedActions.push({ action, keyword, confidence: 0.9 });
        break;
      }
    }
  }

  // Determine intent
  if (detectedActions.length > 0 && !isQuestion) {
    return { type: "action", actions: detectedActions, confidence: 0.9 };
  }

  if (detectedActions.length > 0 && isQuestion) {
    // Both — might be "how to turn on torch?" → answer + show action
    return { type: "mixed", actions: detectedActions, confidence: 0.7 };
  }

  if (isQuestion) {
    return { type: "question", actions: [], confidence: 0.8 };
  }

  // Default: could be either — use LLM to decide
  return { type: "unknown", actions: [], confidence: 0.5 };
}

/**
 * LLM se intent decide karwao (for unknown cases)
 */
export async function llmDetectIntent(message) {
  const config = llmConfig();
  if (!config.enabled || !config.apiKey) return detectIntent(message);

  try {
    const result = await llmJSON({
      model: config.model || "gpt-4o-mini",
      messages: [{
        role: "user",
        content: `Classify this message as ACTION (user wants to DO something on phone) or QUESTION (user wants information).

Message: "${message}"

Respond with JSON: { "type": "action" | "question" | "mixed", "actions": ["list of intended actions if action"], "reasoning": "brief explanation" }

Examples:
- "Torch on karo" → action, ["torch"]
- "Torch kya hai?" → question
- "Torch on karo aur batao kaise kaam karta hai" → mixed, ["torch"]
- "Aaj ka weather kaisa hai" → question
- "YouTube pe R2H video chalao" → action, ["youtube"]`
      }],
      temperature: 0.1
    });

    return {
      type: result.type || "unknown",
      actions: (result.actions || []).map(a => ({ action: a, confidence: 0.8 })),
      reasoning: result.reasoning,
      confidence: 0.85
    };
  } catch (err) {
    return detectIntent(message);
  }
}

/**
 * Main function: Chat message ko process karo
 * Returns: { reply, actionResult, intent }
 */
export async function routeAndExecute(store, { message, sessionId, deviceId = "auto", device = null }) {
  const text = String(message || "").trim();
  if (!text) return { reply: "Message required.", intent: null, actionResult: null };

  // Step 1: Detect intent
  let intent = detectIntent(text);

  // If unknown, use LLM to decide
  if (intent.type === "unknown") {
    intent = await llmDetectIntent(text);
  }

  // Step 2+3: Execute action AND generate reply in parallel (for mixed intent)
  let actionResult = null;
  let actionSummary = "";
  let reply = "";

  const needsAction = intent.type === "action" || intent.type === "mixed";
  const needsReply = intent.type === "question" || intent.type === "mixed" || intent.type === "unknown";

  // Run action dispatch and chat generation in parallel
  const promises = [];

  if (needsAction) {
    promises.push(
      dispatchCommand(store, {
        prompt: text,
        deviceId,
        source: "user",
        skipApproval: false
      }).then(result => {
        actionResult = result;
        actionSummary = result.summary || result.kind || "Action executed";
      }).catch(err => {
        actionResult = { error: err.message };
        actionSummary = `Action failed: ${err.message}`;
      })
    );
  }

  if (needsReply) {
    promises.push(
      import("./session.mjs").then(({ chat }) =>
        chat(store, { sessionId, message: text, device })
      ).then(chatResult => {
        reply = chatResult.reply;
        sessionId = chatResult.sessionId;
      }).catch(() => {
        reply = "Sorry, I couldn't process that.";
      })
    );
  }

  // Wait for both to complete
  await Promise.all(promises);

  // Step 4: Build reply for pure action (no chat reply needed)
  if (intent.type === "action" && !needsReply) {
    // For pure actions, give a confirmation reply
    if (actionResult && !actionResult.error) {
      reply = `✅ ${actionSummary}`;
      if (actionResult.kind === "briefing") {
        reply = actionResult.summary;
      }
      if (actionResult.kind === "schedule") {
        reply = `⏰ Schedule created: ${actionResult.task?.name || "Task"}\n${actionResult.summary}`;
      }
      if (actionResult.kind === "rule") {
        reply = `🔄 Automation created: ${actionResult.rule?.name || "Rule"}`;
      }
    } else {
      reply = `❌ ${actionSummary}`;
    }
  }

  return {
    reply,
    intent,
    actionResult,
    sessionId,
    executed: intent.type === "action" || intent.type === "mixed",
    modelUsed: intent.type === "question" || intent.type === "mixed" ? true : false
  };
}
