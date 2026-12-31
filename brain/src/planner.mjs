import {compoundRequest,workflowInstruction,workflowSchema,validateWorkflow} from './flash-workflow.mjs';
import { guardedFetch } from './llm/spending-guard.mjs';
import { llmJSON, llmConfig as readLlmConfig, SpendingLimitError } from './llm/index.mjs';
import { geminiGenerationConfig, parseGeminiResponse } from './llm/providers/gemini-compat.mjs';
/**
 * MARCUS Natural Language Planner & Optional LLM Reasoning
 */

const SENSITIVE_TYPES = new Set([
  "send_message",
  "send_sms",
  "make_call",
  "reply_notification",
  "take_screenshot",
  "take_photo",
  "ui_tap",
  "ui_scroll",
  "lock_screen",
  "summarize_notifications",
  "save_to_vault",
  "delete_memory",
  "delete_file",
  "delete_vault_entry",
  "run_sandbox_command"
]);

export function isSensitiveAction(action) {
  return Boolean(action && SENSITIVE_TYPES.has(action.type));
}

export function planHasSensitiveActions(actions = []) {
  return actions.some(isSensitiveAction);
}

function parseTime12or24(hourStr, minStr = "0", ampm = "") {
  let hour = Number.parseInt(hourStr, 10);
  const minute = Number.parseInt(minStr || "0", 10);
  const suffix = (ampm || "").toLowerCase();
  if (suffix === "pm" && hour < 12) hour += 12;
  if (suffix === "am" && hour === 12) hour = 0;
  return {
    hour: Math.max(0, Math.min(23, hour)),
    minute: Math.max(0, Math.min(59, minute))
  };
}

function formatHHMM(hour, minute) {
  return `${String(hour).padStart(2, "0")}:${String(minute).padStart(2, "0")}`;
}

function extractActionsDeterministic(text) {
  const actions = [];
  const lower = text.toLowerCase();
  const settings = lower.trim().match(
    /^(?:open\s+)?(wi-?fi|bluetooth|sound|awaz|battery|power|dnd)\s+(?:ki\s+|ka\s+)?settings?(?:\s+(?:kholo|khol|open karo|dikhao))?[.!]?$/
  );
  if (settings) {
    const panel = settings[1].replace('-', '').replace("awaz", "sound").replace("power", "battery");
    return [{type:'open_settings',panel,label:`Open ${panel} settings`,requiresUnlock:true}];
  }

  // Flashlight / Torch
  const torchOn = /\b(?:turn\s+on|enable|activate)\s+(?:the\s+)?(?:flashlight|torch)\b/i.test(text)
    || /^(?:flashlight|torch)\s+on$/i.test(text.trim())
    || /\b(?:torch|flashlight)\s+(?:jalao|jala\s+do|chalu\s+karo|on\s+karo)\b/i.test(text);
  const torchOff = /\b(?:torch|flashlight)\s+(?:bujhao|bujha\s+do|band\s+karo|off\s+karo)\b/i.test(text);
  if (torchOff) {
    actions.push({ type: "set_flashlight", enabled: false, label: "Turn off flashlight", requiresUnlock: false });
  } else if (torchOn) {
    actions.push({
      type: "set_flashlight",
      enabled: true,
      label: "Turn on flashlight",
      requiresUnlock: false
    });
  } else if (/\b(?:turn\s+off|disable|deactivate)\s+(?:the\s+)?(?:flashlight|torch)\b/i.test(text) || /^(?:flashlight|torch)\s+off$/i.test(text.trim())) {
    actions.push({
      type: "set_flashlight",
      enabled: false,
      label: "Turn off flashlight",
      requiresUnlock: false
    });
  }

  // Volume & Ringer ("volume 45", "45 gana chalao", "45% volume")
  const shortVolMatch = text.match(/\b(\d{1,3})\s*%?\s*(?:gana|gaana|song|music|volume)\b/i);
  const volMatch = text.match(/\bvolume\s+(?:to\s+)?(\d{1,3})\s*%?/i) || shortVolMatch;
  if (volMatch) {
    const level = Math.max(0, Math.min(100, Number.parseInt(volMatch[1], 10)));
    actions.push({
      type: "set_volume",
      mode: "level",
      level,
      label: `Set volume to ${level}%`,
      requiresUnlock: false
    });
  } else if (/\b(?:unmute|normal\s+ringer|awaz\s+chalu|sound\s+on)\b/i.test(text)) {
    actions.push({ type: "set_volume", mode: "unmute", label: "Unmute phone", requiresUnlock: false });
  } else if (/\b(?:mute|silent|awaz\s+band|sound\s+off)\b/i.test(text) && !/\bcamera\b/i.test(text)) {
    actions.push({ type: "set_volume", mode: "mute", label: "Mute phone", requiresUnlock: false });
  } else if (/\b(?:vibrate\s+mode|sirf\s+vibrate|vibration\s+mode)\b/i.test(text)) {
    actions.push({ type: "set_volume", mode: "vibrate", label: "Set phone to vibrate", requiresUnlock: false });
  }

  // Media control
  if (/\b(?:next\s+(?:song|track|music)|skip\s+track|agla\s+(?:gaana|song))\b/i.test(text)) {
    actions.push({ type: "media_control", command: "next", label: "Next track", requiresUnlock: false });
  } else if (/\b(?:previous|prev)\s+(?:song|track|music)\b/i.test(text) || /\bpichla\s+(?:gaana|song)\b/i.test(text)) {
    actions.push({ type: "media_control", command: "previous", label: "Previous track", requiresUnlock: false });
  } else if (/\b(?:pause|stop)\s+(?:music|media|song|playback)\b/i.test(text) || /\b(?:gaana|music)\s+(?:roko|band\s+karo)\b/i.test(text)) {
    actions.push({ type: "media_control", command: "pause", label: "Pause media", requiresUnlock: false });
  } else if (/\bplay\s+(?:music|media|song)\b/i.test(text)
      || /\b(?:gaana|gana|music|song)\s+(?:chalao|chalu|bajao|play\s+karo)\b/i.test(text)
      || (shortVolMatch && /\b(?:gana|gaana|song|music)\b/i.test(text))) {
    actions.push({ type: "media_control", command: "play", label: "Play media", requiresUnlock: false });
  }

  // YouTube search: "play Believer on YouTube"
  const ytMatch = text.match(/\bplay\s+(.+?)\s+on\s+youtube\b/i) || text.match(/\byoutube\s+search\s+(.+)$/i);
  if (ytMatch) {
    const query = ytMatch[1].trim();
    actions.push({
      type: "play_youtube",
      query,
      label: `Search YouTube: "${query}"`,
      requiresUnlock: true
    });
  }

  // Google Maps navigation: "navigate to Patna Junction"
  const navMatch = text.match(/\b(?:navigate|directions)\s+(?:to\s+)?(.+)$/i);
  if (navMatch) {
    const destination = navMatch[1].trim();
    actions.push({
      type: "navigate_maps",
      destination,
      label: `Navigate to ${destination}`,
      requiresUnlock: true
    });
  }

  // Open URL
  const urlMatch = text.match(/\b(https?:\/\/\S+)/i);
  if (urlMatch) {
    actions.push({
      type: "open_url",
      url: urlMatch[1],
      label: `Open ${urlMatch[1]}`,
      requiresUnlock: true
    });
  }

  // Speak aloud (Marcus TTS)
  const speakMatch = text.match(/^(?:say|speak(?:\s+aloud)?)\s+(?:on\s+phone\s+)?(.+)$/i);
  if (speakMatch) {
    const spoken = speakMatch[1].trim().replace(/^["']|["']$/g, "");
    actions.push({
      type: "speak_tts",
      text: spoken,
      label: `Speak aloud: "${spoken}"`,
      requiresUnlock: false
    });
  }

  // Ring / Find phone
  if (/\b(?:ring|find)\s+(?:my\s+)?phone\b/i.test(text) || /\bphone\s+(?:bajao|baja\s+do|dhundo|dhundho)\b/i.test(text)) {
    actions.push({
      type: "ring_phone",
      message: "Marcus is locating your phone",
      label: "Ring phone loudly",
      requiresUnlock: false
    });
  }

  // Screenshot
  if (/\b(?:take\s+(?:a\s+)?)?screenshot\b/i.test(text)) {
    actions.push({
      type: "take_screenshot",
      label: "Take screenshot",
      requiresUnlock: false
    });
  }

  // Photo / selfie: "ek photo lo", "click a photo", "back camera se photo lo".
  // Sirf saaf imperative phrasing match hoti hai — "photo bhejo"/"photo dikhao"
  // jaise requests yahan nahi aate.
  const photoRequested =
    /\b(?:take|click|capture|snap|kheench|kheech|khincho|khicho)\s+(?:a\s+|an\s+|the\s+)?(?:photo|picture|selfie)\b/i.test(text)
    || /\b(?:photo|picture|selfie)\s+(?:lo|le|lo\s+na|kheench|kheech|khincho|khicho|click\s+karo|khich\s+do)\b/i.test(text);
  if (photoRequested) {
    const backCamera = /\b(?:back|rear)\s+camera\b/i.test(text);
    actions.push({
      type: "take_photo",
      camera: backCamera ? "back" : "front",
      label: `Take photo with ${backCamera ? "back" : "front"} camera`,
      requiresUnlock: true
    });
  }

  // Timer: "set a timer for 5 minutes"
  const timerMatch = text.match(/\btimer\s+(?:for\s+)?(\d+)\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)/i)
    || text.match(/\btimer\s+(?:lagao|set\s+karo|set)\s+(\d+)\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)/i)
    || text.match(/\b(\d+)\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)\s*(?:ka\s+)?timer/i);
  if (timerMatch) {
    const qty = Number.parseInt(timerMatch[1], 10);
    const unit = timerMatch[2].toLowerCase();
    const seconds = unit.startsWith("h") ? qty * 3600 : unit.startsWith("m") ? qty * 60 : qty;
    actions.push({
      type: "set_timer",
      seconds,
      timerLabel: "Marcus Timer",
      label: `Set timer for ${qty} ${unit}`,
      requiresUnlock: false
    });
  }

  // Clipboard: "copy Hello world to clipboard"
  const clipMatch = text.match(/\bcopy\s+(.+?)\s+to\s+clipboard\b/i)
    || text.match(/\bclipboard\s+(?:me|mein)\s+(?:daalo|copy\s+karo|likho)\s+(.+)$/i)
    || text.match(/^(.+?)\s+clipboard\s+(?:me|mein)\s+copy\s+karo$/i);
  if (clipMatch) {
    const clipText = clipMatch[1].trim().replace(/^["']|["']$/g, "");
    actions.push({
      type: "copy_clipboard",
      text: clipText,
      label: "Copy text to phone clipboard",
      requiresUnlock: false
    });
  }

  // UI Scroll / Tap / Panels
  if (/\bscroll\s+down\b/i.test(text)) {
    actions.push({ type: "ui_scroll", direction: "down", label: "Scroll down", requiresUnlock: true });
  } else if (/\bscroll\s+up\b/i.test(text)) {
    actions.push({ type: "ui_scroll", direction: "up", label: "Scroll up", requiresUnlock: true });
  }
  const tapMatch = text.match(/^tap\s+(.+)$/i);
  if (tapMatch) {
    actions.push({ type: "ui_tap", target: tapMatch[1].trim(), label: `Tap "${tapMatch[1].trim()}"`, requiresUnlock: true });
  }
  if (/\bopen\s+quick\s+settings\b/i.test(text) || /\bquick\s+settings\s+kholo\b/i.test(text) || /\bsettings\s+panel\s+kholo\b/i.test(text)) {
    actions.push({ type: "open_quick_settings", label: "Open Quick Settings", requiresUnlock: false });
  }
  if (/\bopen\s+notifications?\b/i.test(text) || /\bnotification\s*(?:panel|shade)?\s*(?:kholo|dikhao)\b/i.test(text)) {
    actions.push({ type: "open_notifications", label: "Open Notifications Shade", requiresUnlock: false });
  }
  if (/^(?:go\s+)?home(?:\s+jao|\s+pe\s+jao)?$/i.test(text.trim()) || /\bhome\s+(?:jao|pe\s+jao|screen)\b/i.test(text)) {
    actions.push({ type: "navigate_home", label: "Press Android Home", requiresUnlock: true });
  }
  if (/\bback\s+(?:jao|karo)\b/i.test(text) || /^go\s+back$/i.test(text.trim())) {
    actions.push({ type: "navigate_back", label: "Press Android Back", requiresUnlock: true });
  }

  // Open app (skip generic phrases like "open quick settings" / "open notifications" / URLs)
  const KNOWN_APPS = [
    "whatsapp", "whatsapp business", "spotify", "youtube", "chrome", "gmail",
    "maps", "google maps", "instagram", "telegram", "clock", "settings",
    "notion", "camera", "phone", "messages"
  ];
  const openMatch = text.match(/\bopen\s+([A-Za-z0-9_+.-]+)/i);
  let openedApp = null;
  if (
    openMatch &&
    !/\bopen\s+(?:quick\s+settings|notifications?|https?:)/i.test(text)
  ) {
    openedApp = openMatch[1].replace(/[.,!?;:]+$/, "");
    actions.push({
      type: "open_app",
      app: openedApp,
      label: `Open ${openedApp}`,
      requiresUnlock: true
    });
  } else if (/^(?:phone\s+ki\s+|phone\s+)?settings\s+(?:kholo|khol\s+do|open\s+karo|dikhao)[.!?]?$/i.test(text.trim())) {
    actions.push({ type: "open_app", app: "Settings", label: "Open Settings", requiresUnlock: true });
  } else {
    // Hinglish: "Spotify kholo", "WhatsApp khol do", "Clock open karo".
    // Allowlist prevents arbitrary nouns from turning into broken app launches.
    const hindiOpen = text.trim().match(/^([A-Za-z0-9_+.\- ]{2,30}?)\s+(?:kholo|khol\s+do|open\s+karo|chalu\s+karo)[.!]?$/i);
    const candidate = hindiOpen?.[1]?.trim().toLowerCase();
    if (candidate && KNOWN_APPS.includes(candidate)) {
      openedApp = candidate.replace(/\b\w/g, (c) => c.toUpperCase());
      actions.push({
        type: "open_app",
        app: openedApp,
        label: `Open ${openedApp}`,
        requiresUnlock: true
      });
    }
  }

  // WhatsApp / app message: "message Mom that I will be home in 15 minutes"
  const msgMatch =
    text.match(
      /\b(?:message|msg|dm)\s+([A-Za-z0-9_ ]+?)\s+(?:that|saying|:)\s+(.+?)(?:$|\s+and\s+(?:turn|set|notify|save))/i
    ) ||
    text.match(
      /\bwhatsapp\s+([A-Za-z0-9_ ]+?)\s+(?:that|saying|:)\s+(.+?)(?:$|\s+and\s+(?:turn|set|notify|save))/i
    );
  if (msgMatch) {
    const recipient = msgMatch[1].trim();
    const message = msgMatch[2].trim().replace(/^["']|["']$/g, "");
    const targetApp = openedApp || (lower.includes("whatsapp") ? "WhatsApp" : "Messages");
    if (!openedApp && lower.includes("whatsapp")) {
      actions.push({
        type: "open_app",
        app: "WhatsApp",
        label: "Open WhatsApp",
        requiresUnlock: true
      });
    }
    actions.push({
      type: "send_message",
      app: targetApp,
      recipient,
      message,
      label: `Send ${targetApp} message to ${recipient}: "${message}"`,
      requiresUnlock: true
    });
  }

  // Hinglish messaging — zero model calls, approval-gated because sending is sensitive.
  // "Mom ko WhatsApp pe message bhejo ki main aa raha hoon"
  // "WhatsApp pe Mom ko aa gaya bhejo"
  // "Mom ko SMS bhejo dawa aa gayi"
  const questionForm = /\?|\bkaise\b|\bkya\s+(?:tum|aap)\b/i.test(text);
  const hinglishMsgDirect = !msgMatch && !questionForm
    ? text.match(/^\s*(?:please\s+)?([A-Za-z0-9_ ]{1,30}?)\s+ko\s+(whatsapp|sms|message|msg)(?:\s+(?:pe|par))?\s+(?:message\s+|msg\s+)?(?:bhejo|bhej\s+do|kar\s+do)(?:\s+(?:ki|ke|:)\s*|\s+)(.+)$/i)
    : null;
  const hinglishMsgWhatsApp = !msgMatch && !hinglishMsgDirect && !questionForm
    ? text.match(/^\s*(?:please\s+)?whatsapp\s+(?:pe|par)\s+([A-Za-z0-9_ ]{1,30}?)\s+ko\s+(?:(?:message|msg)\s+)?(.+?)\s+(?:bhejo|bhej\s+do)[.!]?$/i)
    : null;
  const hinglishMsg = hinglishMsgDirect
    ? { recipient: hinglishMsgDirect[1], via: hinglishMsgDirect[2], message: hinglishMsgDirect[3] }
    : hinglishMsgWhatsApp
      ? { recipient: hinglishMsgWhatsApp[1], via: "whatsapp", message: hinglishMsgWhatsApp[2] }
      : null;
  if (hinglishMsg) {
    const recipient = hinglishMsg.recipient.trim();
    const via = hinglishMsg.via.toLowerCase();
    const message = hinglishMsg.message.trim().replace(/^["']|["']$/g, "");
    if (recipient && message) {
      if (via === "sms") {
        actions.push({
          type: "send_sms",
          recipient,
          message,
          label: `Send SMS to ${recipient}: "${message}"`,
          requiresUnlock: false
        });
      } else {
        const targetApp = via === "whatsapp" ? "WhatsApp" : "Messages";
        if (via === "whatsapp" && !openedApp) {
          actions.push({ type: "open_app", app: "WhatsApp", label: "Open WhatsApp", requiresUnlock: true });
        }
        actions.push({
          type: "send_message",
          app: targetApp,
          recipient,
          message,
          label: `Send ${targetApp} message to ${recipient}: "${message}"`,
          requiresUnlock: true
        });
      }
    }
  }

  // SMS: "send sms to Mom saying ..." or "text Mom ..."
  const smsMatch = text.match(
    /\b(?:send\s+sms\s+to|sms|text)\s+([A-Za-z0-9_+ ]+?)\s+(?:that|saying|:)\s+(.+)/i
  );
  if (smsMatch && !msgMatch && !hinglishMsg) {
    const recipient = smsMatch[1].trim();
    const message = smsMatch[2].trim().replace(/^["']|["']$/g, "");
    actions.push({
      type: "send_sms",
      recipient,
      message,
      label: `Send SMS to ${recipient}: "${message}"`,
      requiresUnlock: false
    });
  }

  // Call: "call Mom". A verb phrase such as "phone mute karo" is not a call.
  const NOT_A_RECIPIENT = /^(?:mute|unmute|silent|vibrate|lock|unlock|ring|bajao|band|karo|chalu|setting|settings|me|pe|par|on|off|mode|ko|se|ki|ka)\b/i;
  let callMatch = text.match(/\b(?:call|phone|dial)\s+([A-Za-z0-9_+ ]+?)(?:$|\s+and\s+)/i);
  if (callMatch && NOT_A_RECIPIENT.test(callMatch[1].trim())) callMatch = null;
  if (callMatch && !lower.includes("will call") && !lower.includes("auto-reply")) {
    const recipient = callMatch[1].trim();
    actions.push({
      type: "make_call",
      recipient,
      label: `Call ${recipient}`,
      requiresUnlock: false
    });
  } else if (!questionForm && !lower.includes("auto-reply")) {
    // Hinglish: "Mom ko call karo", "Rahul ko phone lagao", "call Dad karo".
    const hindiCall = text.match(/^\s*(?:please\s+)?([A-Za-z0-9_ ]{1,30}?)\s+ko\s+(?:call|phone)\s+(?:karo|lagao|kar\s+do|bajao)[.!]?$/i)
      || text.match(/^\s*(?:please\s+)?call\s+([A-Za-z0-9_ ]{1,30}?)\s+(?:karo|lagao|kar\s+do)[.!]?$/i);
    const recipient = hindiCall?.[1]?.trim();
    if (recipient && !NOT_A_RECIPIENT.test(recipient)) {
      actions.push({
        type: "make_call",
        recipient,
        label: `Call ${recipient}`,
        requiresUnlock: false
      });
    }
  }

  // Do Not Disturb
  if (/\b(?:turn\s+on|enable|activate)\s+(?:do\s+not\s+disturb|dnd)\b/i.test(text) || /\bdnd\s*(?:on|chalu|lagao|enable)\b/i.test(text)) {
    actions.push({
      type: "set_dnd",
      enabled: true,
      label: "Enable Do Not Disturb",
      requiresUnlock: false
    });
  } else if (/\b(?:turn\s+off|disable|deactivate)\s+(?:do\s+not\s+disturb|dnd)\b/i.test(text) || /\bdnd\s*(?:off|band|hatao|disable)\b/i.test(text)) {
    actions.push({
      type: "set_dnd",
      enabled: false,
      label: "Disable Do Not Disturb",
      requiresUnlock: false
    });
  }

  // Brightness
  const brightMatch = text.match(/\bbrightness\s+(?:to\s+)?(\d{1,3})\s*%?/i);
  if (brightMatch) {
    const level = Math.max(5, Math.min(100, Number.parseInt(brightMatch[1], 10)));
    actions.push({
      type: "set_brightness",
      level,
      label: `Set screen brightness to ${level}%`,
      requiresUnlock: false
    });
  }

  // Alarm
  const alarmMatch = text.match(/\balarm\s+(?:for|at)\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?/i)
    || text.match(/\balarm\s+(?:lagao|set\s+karo|banao|set)\s*(?:for\s+|at\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?/i)
    || text.match(/\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\s*baje\s*(?:ka\s+)?alarm/i);
  if (alarmMatch) {
    const { hour, minute } = parseTime12or24(alarmMatch[1], alarmMatch[2], alarmMatch[3]);
    const hhmm = formatHHMM(hour, minute);
    actions.push({
      type: "set_alarm",
      time: hhmm,
      alarmLabel: "Marcus Alarm",
      label: `Set alarm for ${hhmm}`,
      requiresUnlock: false
    });
  }

  // Summarize notifications & save to Notion / Google Drive
  if (/\bsummarize\b.*\bnotifications?\b/i.test(text)) {
    actions.push({
      type: "summarize_notifications",
      label: "Summarize unread notifications",
      requiresUnlock: false
    });
  }

  if (/\b(?:save|sync|backup|send)\b.*\b(?:to\s+)?(notion|google\s*drive|drive)\b/i.test(text)) {
    const destMatch = text.match(/\b(notion|google\s*drive|drive)\b/i);
    const destination =
      destMatch && /drive/i.test(destMatch[1]) ? "Google Drive" : "Notion";
    actions.push({
      type: "save_to_vault",
      destination,
      title: /\bsummarize\b/i.test(text)
        ? "Unread Notifications Summary"
        : "Marcus Cloud Note",
      label: `Save summary to ${destination} vault`,
      requiresUnlock: false
    });
  }

  // Android does not give ordinary apps a reliable silent battery-saver toggle.
  // Open the real panel rather than acknowledging a toggle that never happened.
  if (/\bbattery\s+saver\b/i.test(text)) {
    actions.push({
      type: "open_settings",
      panel: "battery",
      label: "Open battery saver settings — toggle manually",
      requiresUnlock: true
    });
  }

  // Notify me
  const notifyMatch = text.match(/\bnotify\s+me\s+(?:that\s+|with\s+|:)?(.+?)$/i);
  if (notifyMatch) {
    const message = notifyMatch[1].trim().replace(/^["']|["']$/g, "");
    actions.push({
      type: "notify",
      title: "MARCUS",
      message,
      label: `Send notification: "${message}"`,
      requiresUnlock: false
    });
  }

  // Lock / Home / Back
  if (/\block\s+(?:the\s+)?(?:phone|screen|device)\b/i.test(text)
    || /\b(?:phone|screen)\s+lock\s+(?:karo|kar\s+do)\b/i.test(text)
    || /^lock\s+(?:karo|kar\s+do)$/i.test(text.trim())) {
    actions.push({ type: "lock_screen", label: "Lock device screen", requiresUnlock: false });
  }
  if (/\bgo\s+home\b/i.test(text)) {
    actions.push({ type: "navigate_home", label: "Press Android Home", requiresUnlock: true });
  }
  if (/\bgo\s+back\b/i.test(text)) {
    actions.push({ type: "navigate_back", label: "Press Android Back", requiresUnlock: true });
  }

  // Fallback generic notification/agent step if nothing matched
  if (actions.length === 0) {
    actions.push({
      type: "notify",
      title: "MARCUS",
      message: text.trim(),
      label: `Execute intent: "${text.trim()}"`,
      requiresUnlock: false
    });
  }

  return actions;
}

export function planDeterministic(prompt, now = new Date()) {
  const clean = String(prompt || "").trim();
  if (!clean) {
    return {
      kind: "command",
      summary: "Empty command",
      actions: []
    };
  }

  // 1. Check Event Rule: "When ..."
  const whenMatch = clean.match(/^when\s+(.+?)(?:,\s*|\s+then\s+|\s+auto-reply\s+)(.+)$/i);
  if (whenMatch || /^when\s+/i.test(clean)) {
    const lower = clean.toLowerCase();

    // WhatsApp / notification rule
    const notifMatch = clean.match(
      /^when\s+(?:i\s+(?:get|receive)\s+a\s+)?(whatsapp|sms|gmail|slack|telegram|notification)(?:\s+message)?(?:\s+from\s+([A-Za-z0-9_ ]+?))?(?:,\s*|\s+then\s+)(.+)$/i
    );
    if (notifMatch) {
      const rawApp = notifMatch[1];
      const app =
        rawApp.toLowerCase() === "whatsapp"
          ? "WhatsApp"
          : rawApp.toLowerCase() === "gmail"
            ? "Gmail"
            : rawApp.toLowerCase() === "notification"
              ? "*"
              : rawApp;
      const sender = notifMatch[2] ? notifMatch[2].trim() : "";
      const actionText = notifMatch[3].trim();

      let actions;
      const autoReplyMatch = actionText.match(/^(?:auto-?reply|reply)\s+(.+)$/i);
      if (autoReplyMatch) {
        const replyText = autoReplyMatch[1].trim().replace(/^["']|["']$/g, "");
        actions = [
          {
            type: "reply_notification",
            app,
            sender: sender || "Sender",
            message: replyText,
            label: `Auto-reply on ${app}${sender ? ` to ${sender}` : ""}: "${replyText}"`,
            requiresUnlock: false
          }
        ];
      } else {
        actions = extractActionsDeterministic(actionText);
      }

      return {
        kind: "rule",
        summary: `Event rule created for ${app}${sender ? ` from ${sender}` : ""}`,
        actions,
        rule: {
          name: `${app} ${sender ? `from ${sender}` : "notification"} rule`,
          event_type: "notification",
          condition: {
            app,
            ...(sender ? { sender } : {})
          },
          cooldown_seconds: 30,
          actions
        }
      };
    }

    // Battery threshold rule
    const batRuleMatch = clean.match(
      /battery\s*(?:<|is\s+below|drops\s+below|under)\s*(\d{1,3})\s*%?(?:,|\s+then|\s+)(.+)$/i
    );
    if (batRuleMatch) {
      const threshold = Number.parseInt(batRuleMatch[1], 10);
      const actionText = batRuleMatch[2].trim();
      const actions = extractActionsDeterministic(actionText);
      return {
        kind: "rule",
        summary: `Telemetry rule created for battery < ${threshold}%`,
        actions,
        rule: {
          name: `Battery < ${threshold}%`,
          event_type: "telemetry",
          condition: { battery_lt: threshold },
          cooldown_seconds: 60,
          actions
        }
      };
    }

    // Wi-Fi rule
    const wifiRuleMatch = clean.match(
      /wi-?fi\s+(?:connects\s+to|is|equals)\s+([A-Za-z0-9_.-]+)(?:,|\s+then|\s+)(.+)$/i
    );
    if (wifiRuleMatch) {
      const ssid = wifiRuleMatch[1].trim();
      const actionText = wifiRuleMatch[2].trim();
      const actions = extractActionsDeterministic(actionText);
      return {
        kind: "rule",
        summary: `Telemetry rule created for Wi-Fi "${ssid}"`,
        actions,
        rule: {
          name: `Wi-Fi == ${ssid}`,
          event_type: "telemetry",
          condition: { wifi_equals: ssid },
          cooldown_seconds: 60,
          actions
        }
      };
    }

    // Generic fallback when-rule
    if (lower.startsWith("when ")) {
      const body = whenMatch ? whenMatch[2].trim() : clean.replace(/^when\s+/i, "");
      const actions = extractActionsDeterministic(body);
      return {
        kind: "rule",
        summary: "Event rule created",
        actions,
        rule: {
          name: clean.slice(0, 60),
          event_type: "notification",
          condition: { app: "*" },
          cooldown_seconds: 60,
          actions
        }
      };
    }
  }

  // 2. Check One-shot delay: "In 20 seconds ..." / "In 5 minutes ..."
  const delayMatch = clean.match(
    /^in\s+(\d+)\s+(seconds?|secs?|minutes?|mins?|hours?|hrs?)\s+(.+)$/i
  );
  if (delayMatch) {
    const qty = Number.parseInt(delayMatch[1], 10);
    const unit = delayMatch[2].toLowerCase();
    const rest = delayMatch[3].trim();
    const multiplier = unit.startsWith("h") ? 3600_000 : unit.startsWith("m") ? 60_000 : 1000;
    const runAt = new Date(now.getTime() + qty * multiplier).toISOString();
    const actions = extractActionsDeterministic(rest);
    return {
      kind: "schedule",
      summary: `Scheduled one-shot task in ${qty} ${unit}`,
      actions,
      schedule: {
        name: `In ${qty} ${unit}: ${rest.slice(0, 48)}`,
        schedule_type: "once",
        run_at: runAt,
        cron_expr: null,
        interval_seconds: null,
        actions
      }
    };
  }

  // 3. Check Cron / Recurring Schedule: "Every weekday at 8:30 AM ...", "Every day at ...", "Every 15 minutes ..."
  const weekdayMatch = clean.match(
    /^every\s+weekday\s+at\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\s+(.+)$/i
  );
  if (weekdayMatch) {
    const { hour, minute } = parseTime12or24(weekdayMatch[1], weekdayMatch[2], weekdayMatch[3]);
    const rest = weekdayMatch[4].trim();
    const actions = extractActionsDeterministic(rest);
    const cronExpr = `${minute} ${hour} * * 1-5`;
    return {
      kind: "schedule",
      summary: `Scheduled weekday cron (${cronExpr})`,
      actions,
      schedule: {
        name: `Weekdays ${formatHHMM(hour, minute)}: ${rest.slice(0, 48)}`,
        schedule_type: "cron",
        cron_expr: cronExpr,
        interval_seconds: null,
        run_at: null,
        actions
      }
    };
  }

  const dailyMatch = clean.match(
    /^every\s+day\s+at\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\s+(.+)$/i
  );
  if (dailyMatch) {
    const { hour, minute } = parseTime12or24(dailyMatch[1], dailyMatch[2], dailyMatch[3]);
    const rest = dailyMatch[4].trim();
    const actions = extractActionsDeterministic(rest);
    const cronExpr = `${minute} ${hour} * * *`;
    return {
      kind: "schedule",
      summary: `Scheduled daily cron (${cronExpr})`,
      actions,
      schedule: {
        name: `Daily ${formatHHMM(hour, minute)}: ${rest.slice(0, 48)}`,
        schedule_type: "cron",
        cron_expr: cronExpr,
        interval_seconds: null,
        run_at: null,
        actions
      }
    };
  }

  const intervalMatch = clean.match(
    /^every\s+(\d+)\s+(seconds?|secs?|minutes?|mins?|hours?|hrs?)\s+(.+)$/i
  );
  if (intervalMatch) {
    const qty = Number.parseInt(intervalMatch[1], 10);
    const unit = intervalMatch[2].toLowerCase();
    const rest = intervalMatch[3].trim();
    const secs = unit.startsWith("h") ? qty * 3600 : unit.startsWith("m") ? qty * 60 : qty;
    const actions = extractActionsDeterministic(rest);
    return {
      kind: "schedule",
      summary: `Scheduled interval every ${secs}s`,
      actions,
      schedule: {
        name: `Every ${qty} ${unit}: ${rest.slice(0, 48)}`,
        schedule_type: "interval",
        cron_expr: null,
        interval_seconds: Math.max(5, secs),
        run_at: null,
        actions
      }
    };
  }

  // 4. Immediate command
  const actions = extractActionsDeterministic(clean);
  return {
    kind: "command",
    summary: actions.map((a) => a.label).join(" -> "),
    actions
  };
}

export async function planCommand(prompt, llmConfig = null, now = new Date(), forceWorkflow = false) {
  const deterministic = planDeterministic(prompt, now);
  const geminiApiKey = process.env.GEMINI_API_KEY || process.env.GOOGLE_API_KEY;
  const unified = readLlmConfig();
  const hasExplicitRoute = unified.enabled && Object.keys(unified.models || {}).length > 0;
  if (forceWorkflow && !geminiApiKey && !hasExplicitRoute) {
    throw Object.assign(new Error("Workflow planner is not configured. Nothing was queued."), { status: 400 });
  }

  // Unified, provider-agnostic action planner. Every device action and compound
  // workflow uses the same configured JARVIS_LLM_MODEL route as chat, with the
  // same spending guard, timeout and retry. Swapping the test Gemini key for a
  // final agent key changes one env var, not the planner code.
  if (hasExplicitRoute) {
    if (!forceWorkflow && deterministic.kind !== "command") return deterministic;
    const multi = forceWorkflow || compoundRequest(prompt);
    const fallbackIntent = deterministic.actions.some((a) => a.label?.startsWith("Execute intent:"));
    if (!multi && !fallbackIntent) return deterministic;
    try {
      const { data } = await llmJSON({
        task: "plan",
        route: "planner",
        schema: workflowSchema,
        schemaName: "plan",
        messages: [
          { role: "system", content: multi ? workflowInstruction : workflowInstruction.replace("Use 2–8 steps.", "Use 1–8 steps. Do not add steps to a single-action request.") },
          { role: "user", content: prompt }
        ],
        maxTokens: 900,
        temperature: 0.1,
        retryAttempts: 1
      });
      const plan = validateWorkflow(data, multi ? 2 : 1);
      return { ...plan, summary: `Model plan · ${plan.summary}`, planSource: "model" };
    } catch (err) {
      if (err instanceof SpendingLimitError || err?.name === "SpendingLimitError") throw err;
      const detail = String(err?.message || "model unavailable").slice(0, 120);
      throw Object.assign(
        new Error(`Action planner unavailable (${detail}). Nothing was queued; try again or use a built-in command.`),
        { status: 400, code: "PLANNER_UNAVAILABLE" }
      );
    }
  }

  // Only send unresolved immediate commands to the managed Flash endpoint. Known
  // routines, schedules and deterministic actions need no round trip or quota.
  if (geminiApiKey) {
    if (!forceWorkflow && deterministic.kind !== "command") return deterministic;
    const multi = forceWorkflow || compoundRequest(prompt);
    if (!multi && !deterministic.actions.some(a => a.label?.startsWith("Execute intent:"))) return deterministic;
    const unavailable = () => {
      throw Object.assign(new Error("Gemini planner unavailable. Nothing was queued; try again or use a built-in command."), {status:400});
    };
    try {
      const model = process.env.GEMINI_FLASH_MODEL;
      if (!model) {
        if (forceWorkflow) throw Object.assign(new Error("Set GEMINI_FLASH_MODEL explicitly; no model request was sent."), { status: 400 });
        return deterministic;
      }
      if (!/^gemini-[a-z0-9.-]*flash[a-z0-9.-]*$/.test(model)) return unavailable();
      const res = await guardedFetch(`https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, {
        method: "POST", redirect: "error", signal: AbortSignal.timeout(30_000),
        headers: {"Content-Type":"application/json", "x-goog-api-key":geminiApiKey},
        body: JSON.stringify({
          systemInstruction: {parts:[{text:multi ? workflowInstruction : workflowInstruction.replace("Use 2–8 steps.", "Use 1–8 steps. Do not add steps to a single-action request.")}]},
          contents: [{role:"user",parts:[{text:prompt}]}],
          generationConfig: geminiGenerationConfig({
            model,
            temperature: 0.1,
            thinkingLevel: "low",
            responseFormat: { jsonSchema: workflowSchema }
          })
        })
      }, {
        provider: "gemini",
        model,
        baseUrl: "https://generativelanguage.googleapis.com/v1beta",
        task: multi ? "multi_step_automation" : "quick_command",
        env: process.env
      });
      if (!res.ok) {
        const reason = res.status === 429 ? "Gemini quota or rate limit reached" : [401,403].includes(res.status) ? "Gemini rejected the server credential" : res.status === 404 ? "Configured Gemini model not available" : `Gemini returned HTTP ${res.status}`;
        throw Object.assign(new Error(`${reason}. Nothing was queued.`), {status:400});
      }
      const data = await res.json();
      const payload = JSON.parse(parseGeminiResponse(data, { model }).content || "{}");
      const plan = validateWorkflow(payload, multi ? 2 : 1);
      return {...plan, summary:`Gemini Flash · ${plan.summary}`};
    } catch (err) {
      if (err.status === 400 || err.name === "SpendingLimitError") throw err;
      return unavailable();
    }
  }

  // If LLM is disabled or not configured, return deterministic plan immediately
  if (!llmConfig?.enabled || !llmConfig?.apiKey || !llmConfig?.baseUrl || !llmConfig?.model) {
    return deterministic;
  }

  try {
    const res = await guardedFetch(llmConfig.baseUrl, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${llmConfig.apiKey}`
      },
      body: JSON.stringify({
        model: llmConfig.model,
        temperature: 0.1,
        response_format: { type: "json_object" },
        messages: [
          {
            role: "system",
            content:
              "You are MARCUS Android Agent Planner. Convert the user's natural language request into a JSON object with keys: kind ('command'|'schedule'|'rule'), summary (string), and actions (array of action objects with 'type', 'label', 'requiresUnlock', and parameters like app, recipient, message, level, enabled, time, destination, title). Available action types: open_app, send_message, send_sms, make_call, set_dnd, set_brightness, set_alarm, set_battery_saver, summarize_notifications, save_to_vault, notify, lock_screen, navigate_home, navigate_back, reply_notification."
          },
          { role: "user", content: prompt }
        ]
      })
    }, {
      provider: llmConfig.provider || "openai",
      model: llmConfig.model,
      baseUrl: llmConfig.baseUrl,
      task: "plan",
      env: process.env
    });

    if (!res.ok) return deterministic;
    const data = await res.json();
    const raw = data?.choices?.[0]?.message?.content;
    if (!raw) return deterministic;
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed.actions) || parsed.actions.length === 0) {
      return deterministic;
    }
    return {
      ...deterministic,
      summary: parsed.summary || deterministic.summary,
      actions: parsed.actions
    };
  } catch (err) {
    if (err?.name === "SpendingLimitError") throw err;
    return deterministic;
  }
}
