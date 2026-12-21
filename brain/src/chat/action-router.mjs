/**
 * MARCUS — Action Router
 * Chat message se intent detect karo → Execute karo (sirf jawab nahi!)
 *
 * Flow:
 * 1. User: "Torch on karo" → Detect ACTION intent → Execute on phone
 * 2. User: "Torch kya hai?" → Detect QUESTION intent → Answer via LLM
 * 3. User: "Torch on karo aur brightness 80% karo" → Multiple actions → Execute all
 */

import { dispatchCommand, resolveTargetDevice } from "../engine.mjs";
import { llmConfig, llmJSON } from "../llm/index.mjs";
import { logModelError } from "../llm/tracing.mjs";
import { chat } from "./session.mjs";
import { handleDirectMarcusRequest, stripWakeWord, resolveOperatorProfile } from "../marcus-request.mjs";
import { createDeviceAutomation } from "../device-automation.mjs";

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
  briefing: ["aaj ki briefing", "daily briefing"],
  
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

  const scheduleSyntax = /^(?:(?:please\s+)?remind\s+me\s+)?(?:in\s+\d+\s+(?:seconds?|secs?|minutes?|mins?|hours?|hrs?)\b|every\s+(?:day|weekday|\d+\s+(?:seconds?|secs?|minutes?|mins?|hours?|hrs?))\b|daily\b)/i.test(lower);
  const isBriefingRequest = detectedActions.some((item) => item.action === "briefing");
  if (!isQuestion && scheduleSyntax && !isBriefingRequest && !detectedActions.some((item) => item.action === "schedule")) {
    detectedActions.push({ action: "schedule", keyword: "time-based request", confidence: 0.9 });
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
export async function llmDetectIntent(message, { store = null, sessionId = null } = {}) {
  const config = llmConfig();
  if (!config.enabled) return detectIntent(message);

  try {
    const result = await llmJSON({
      task: "classify",
      route: "chat",
      store,
      sessionId,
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

    const data = result.data || {};
    return {
      type: data.type || "unknown",
      actions: (Array.isArray(data.actions) ? data.actions : []).map(a => ({ action: a, confidence: 0.8 })),
      reasoning: data.reasoning,
      confidence: 0.85
    };
  } catch (err) {
    await logModelError(store, "Intent classification unavailable", err);
    return detectIntent(message);
  }
}

/**
 * Main function: Chat message ko process karo
 * Returns: { reply, actionResult, intent }
 */
export async function routeAndExecute(store, { message, sessionId, deviceId = "auto", device = null, operator = null, source = "user" }) {
  const rawText = String(message || "").trim();
  if (!rawText) return { reply: "Message required.", intent: null, actionResult: null };
  const text = stripWakeWord(rawText);
  const settings = await store.getSettings();
  let session = sessionId ? await store.getSession(sessionId) : null;
  const sessionOwnerId = device?.id || (deviceId === "auto" ? null : deviceId);
  if (session && sessionOwnerId && session.device_id !== sessionOwnerId) {
    throw Object.assign(new Error("This chat session does not belong to this phone"), { status: 403 });
  }
  const ensureSession = async () => {
    if (!session) {
      const { makeId } = await import("../store.mjs");
      session = await store.createSession({
        id: makeId("chat"),
        device_id: device?.id || (deviceId === "auto" ? null : deviceId),
        title: rawText.slice(0, 80),
        messages: []
      });
    }
    sessionId = session.id;
    return session;
  };
  const directDevice = device?.telemetry ? device : await resolveTargetDevice(store, deviceId).catch(() => device);
  const profile = resolveOperatorProfile(settings, operator || directDevice?.operator_profile || null);
  const direct = await handleDirectMarcusRequest(store, {
    prompt: rawText,
    settings,
    device: directDevice,
    operator,
    source,
    deviceId
  });
  if (direct) {
    session = await ensureSession();
    const reply = direct.summary;
    const history = Array.isArray(session.messages) ? session.messages : [];
    await store.updateSession(sessionId, {
      messages: [
        ...history,
        { role: "user", content: rawText },
        { role: "assistant", content: reply }
      ].slice(-40)
    });
    return {
      reply,
      intent: { type: "direct", actions: [], confidence: 1 },
      actionResult: direct,
      sessionId,
      executed: false,
      modelUsed: false,
      direct: true
    };
  }
  if (!text) return { reply: "Say a command after “Marcus”, for example: Marcus, status report.", intent: null, actionResult: null, sessionId };

  // Step 1: Detect intent
  let intent = detectIntent(text);

  // If unknown, use LLM to decide
  if (intent.type === "unknown") {
    intent = await llmDetectIntent(text, { store, sessionId });
  }

  // Step 2+3: Execute action AND generate reply in parallel (for mixed intent)
  let actionResult = null;
  let actionSummary = "";
  let reply = "";
  let modelUsed = false;
  let modelError = null;
  let modelErrorCode = null;

  const needsAction = intent.type === "action" || intent.type === "mixed";
  const needsReply = intent.type === "question" || intent.type === "mixed" || intent.type === "unknown";

  // Run action dispatch and chat generation in parallel
  const promises = [];

  if (needsAction) {
    const scheduleRequest = source === "device" && intent.actions.some((item) => item.action === "schedule");
    const actionPromise = scheduleRequest
      ? createDeviceAutomation(store, { prompt: text, deviceId })
      : dispatchCommand(store, {
          prompt: text,
          deviceId,
          source,
          operator,
        });
    promises.push(
      actionPromise.then(result => {
        actionResult = result;
        actionSummary = result.summary || result.kind || "Command submitted";
      }).catch(err => {
        actionResult = { error: err.message };
        actionSummary = `Command not accepted: ${err.message}`;
      })
    );
  }

  if (needsReply) {
    promises.push(
      chat(store, { sessionId, message: text, device: directDevice, operator })
      .then(chatResult => {
        reply = chatResult.reply;
        sessionId = chatResult.sessionId;
        modelUsed = chatResult.modelUsed === true;
        modelError = chatResult.modelError || null;
        if (chatResult.modelErrorCode) modelErrorCode = chatResult.modelErrorCode;
      }).catch(() => {
        reply = "Sorry, I couldn't process that.";
      })
    );
  }

  // Wait for both to complete
  await Promise.all(promises);

  // Step 4: Build an honest reply for pure actions (queued is not executed).
  if (intent.type === "action" && !needsReply) {
    const commandStatus = actionResult?.command?.status;
    if (actionResult && !actionResult.error) {
      if (commandStatus === "awaiting_approval") {
        reply = `Understood, ${profile.name}. This sensitive action is waiting for your explicit approval. Nothing has been sent or changed yet.`;
      } else if (commandStatus === "queued") {
        const detail = (actionResult.command?.result_message || "The steps are queued for this phone")
          .trim()
          .replace(/[.!?]+$/, "");
        const confirmation = /not confirmed|acknowledg/i.test(detail)
          ? ""
          : " Execution is not confirmed until the handset acknowledges it.";
        reply = `Command received, ${profile.name}. ${detail}.${confirmation}`;
      } else if (commandStatus === "failed") {
        reply = `I could not complete that command, ${profile.name}. ${actionResult.command?.result_message || actionSummary}`;
      } else if (commandStatus === "completed") {
        reply = `Completed: ${actionResult.command?.result_message || actionSummary}`;
      } else if (commandStatus) {
        reply = `Command status is ${commandStatus}, ${profile.name}. ${actionResult.command?.result_message || actionSummary} No completion is being assumed.`;
      } else {
        reply = actionSummary;
      }
      if (actionResult.kind === "briefing") reply = actionResult.summary;
      if (actionResult.kind === "schedule") {
        reply = actionResult.duplicate
          ? `Existing schedule: ${actionResult.task?.name || "Task"}. ${actionResult.summary}`
          : `Schedule created: ${actionResult.task?.name || "Task"}. ${actionResult.summary}`;
      }
      if (actionResult.kind === "rule") {
        reply = actionResult.duplicate
          ? `Existing rule: ${actionResult.rule?.name || "Rule"}. ${actionResult.summary}`
          : `Automation rule created: ${actionResult.rule?.name || "Rule"}. ${actionResult.summary}`;
      }
    } else {
      reply = `❌ ${actionSummary}`;
    }
  }

  const commandStatus = actionResult?.command?.status;
  return {
    reply,
    intent,
    actionResult,
    sessionId,
    executed: commandStatus === "completed",
    dispatchStatus: commandStatus || (actionResult?.kind || null),
    modelUsed,
    ...(modelError ? { modelError } : {}),
    ...(modelErrorCode ? { modelErrorCode } : {})
  };
}
