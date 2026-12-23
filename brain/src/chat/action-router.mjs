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
import { chat } from "./session.mjs";
import { handleDirectMarcusRequest, stripWakeWord, resolveOperatorProfile } from "../marcus-request.mjs";
import { createDeviceAutomation } from "../device-automation.mjs";
import { failureHint } from "../llm/failure-hints.mjs";

// Action keywords — ye words dikhe toh command hai, question nahi
const ACTION_KEYWORDS = {
  // Phone control
  torch: ["torch on", "flashlight on", "flashlight chalu", "torch chalu", "light on", "torch jalao", "light jalao", "torch on karo"],
  torch_off: ["torch off", "flashlight off", "flashlight band", "torch band", "torch bujhao", "light band karo"],
  dnd_on: ["dnd on", "do not disturb on", "dnd chalu", "silent mode on"],
  dnd_off: ["dnd off", "do not disturb off", "dnd band"],
  brightness: ["brightness", "screen light", "brightness set", "brightness badhao", "brightness kam"],
  volume: ["volume", "awaz", "sound set", "volume up", "volume down", "volume badhao"],
  mute: ["mute karo", "phone mute", "silent karo", "awaz band", "sound off"],
  unmute: ["unmute", "awaz chalu", "normal mode", "sound on"],
  vibrate_mode: ["vibrate mode", "sirf vibrate", "vibration mode"],
  screenshot: ["screenshot", "screen shot", "screenshot le", "screen capture"],
  take_photo: [
    "photo lo", "photo le", "photo kheench", "photo kheech", "photo khincho", "photo khicho",
    "photo click", "click a photo", "click photo", "click a picture", "click picture",
    "take a photo", "take photo", "take a picture", "take selfie",
    "selfie lo", "selfie le", "selfie kheench", "selfie kheech", "selfie khincho", "selfie khicho",
    "picture lo", "picture le", "capture a photo", "snap a photo"
  ],
  lock: ["lock the screen", "screen lock", "phone lock", "lock karo"],
  unlock: ["unlock", "screen unlock"],
  ring: ["ring my phone", "phone ring", "ring karo", "find my phone", "phone dhundo", "phone bajao", "phone dhundho"],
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
  play_music: ["play music", "music chalu", "gaana chalao", "play song", "music play", "music bajao", "song chalao"],
  pause_music: ["pause music", "music band", "rok do", "pause karo", "gaana roko", "music roko"],
  next_song: ["next song", "agla gaana", "next track", "agla song"],
  prev_song: ["previous song", "pichla gaana", "previous track", "pichla song"],
  
  // Navigation
  navigate: ["navigate", "direction", "rasta batao", "map pe", "take me to", "go to"],
  youtube: ["youtube pe", "youtube search", "youtube chalao", "play on youtube", "youtube video"],
  
  // Schedules
  schedule: ["schedule", "remind me", "yaad dilana", "remind", "set reminder", "yaad rakhna"],
  briefing: ["aaj ki briefing", "daily briefing"],
  
  // Panels, navigation and clipboard
  quick_settings: ["quick settings", "settings panel", "notification panel", "notifications kholo", "notification dikhao"],
  navigation: ["home jao", "back jao", "go back", "ghar jao"],
  clipboard: ["clipboard me", "clipboard mein", "clipboard pe copy"],
  settings_panel: ["wifi settings", "wifi ki setting", "bluetooth settings", "bluetooth ki setting", "awaz ki setting", "battery settings", "sound settings", "power settings"],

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

  // Default: could be either — the chat request decides (see routeAndExecute)
  return { type: "unknown", actions: [], confidence: 0.5 };
}

/**
 * Main function: Chat message ko process karo
 * Returns: { reply, actionResult, intent }
 */
export async function routeAndExecute(store, { message, sessionId, deviceId = "auto", device = null, operator = null, source = "user" }) {
  const rawText = String(message || "").trim();
  if (!rawText) return { reply: "Pehle kuch likho ya bolo.", intent: null, actionResult: null };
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
  if (!text) return { reply: "‘Marcus’ ke baad command bolo, jaise: Marcus, status report.", intent: null, actionResult: null, sessionId };

  // Step 1: Detect intent
  let intent = detectIntent(text);
  let actionResult = null;
  let actionSummary = "";
  let reply = "";
  let modelUsed = false;
  let modelError = null;
  let modelErrorCode = null;

  const answer = async ({ allowPhoneAction = false } = {}) => {
    try {
      const chatResult = await chat(store, { sessionId, message: text, device: directDevice, operator, allowPhoneAction });
      sessionId = chatResult.sessionId;
      modelUsed = chatResult.modelUsed === true;
      if (chatResult.phoneAction) {
        intent = { type: "action", actions: [{ action: chatResult.phoneAction, confidence: 0.8 }], confidence: 0.85 };
        return;
      }
      reply = chatResult.reply;
      modelError = chatResult.modelError || null;
      modelErrorCode = chatResult.modelErrorCode || null;
    } catch (err) {
      const hint = failureHint(err);
      reply = hint
        ? `${hint.reason}. ${hint.fix}`
        : "Model se jawab nahi aaya; koi action nahi chala. Dobara koshish karein ya built-in command use karein.";
    }
  };

  // If keywords could not decide, one chat request either answers or asks for
  // the phone action.
  if (intent.type === "unknown") await answer({ allowPhoneAction: true });

  // Step 2+3: Execute action AND generate reply in parallel (for mixed intent)
  const needsAction = intent.type === "action" || intent.type === "mixed";
  const needsReply = intent.type === "question" || intent.type === "mixed";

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
        const hint = failureHint(err);
        actionResult = { error: err.message, ...(hint || {}) };
        actionSummary = hint
          ? `${hint.reason}. ${hint.fix} Nothing was queued.`
          : `Command not accepted: ${err.message}`;
      })
    );
  }

  if (needsReply) promises.push(answer());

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
      reply = `Nahi ho paya: ${actionSummary}`;
    }
  }

  // Make agent participation visible instead of silently falling back.
  const agentStatus = actionResult?.agentStatus || null;
  const agentReason = actionResult?.agentReason || "";
  if (agentStatus && !actionResult?.error && !reply.includes("Agent:")) {
    const line = agentStatus === "model"
      ? "Agent: model plan."
      : agentStatus === "deterministic"
        ? "Agent: known command, deterministic path."
        : `Agent: deterministic fallback (${agentReason || "model plan unavailable"}).`;
    reply = `${reply}\n${line}`.trim();
  }
  const hint = actionResult?.code || actionResult?.reason
    ? { code: actionResult.code, reason: actionResult.reason, fix: actionResult.fix }
    : null;

  const commandStatus = actionResult?.command?.status;
  return {
    reply,
    intent,
    actionResult,
    sessionId,
    executed: commandStatus === "completed",
    dispatchStatus: commandStatus || (actionResult?.kind || null),
    modelUsed,
    ...(agentStatus ? { agentStatus, agentReason } : {}),
    ...(hint ? hint : {}),
    ...(modelError ? { modelError } : {}),
    ...(modelErrorCode ? { modelErrorCode } : {})
  };
}
