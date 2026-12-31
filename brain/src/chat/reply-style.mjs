/**
 * Marcus ke human replies — 15 alag-alag lines har mood ke liye, seedha
 * Hinglish, bina kisi robot/technical word ke. Ek hi line baar baar nahi aati:
 * har request par agla number ghoom kar aata hai.
 */

export const START_LINES = [
  "Bss abhi krta hu sir…",
  "Haan sir, abhi dekh leta hu.",
  "Challenge accepted sir, abhi kar deta hu.",
  "Thoda sa await karo sir, chal raha hai.",
  "Ji boss, abhi firi bhej diya.",
  "Kar raha hu sir, tension mat lo.",
  "Haan ji, abhi haath laga diya.",
  "Bilkul sir, abhi ho jayega.",
  "Chal gaya kaam sir, bas phone ka thoda intazaar.",
  "Ji sir, tune kar diya — abhi chal raha hai.",
  "Haan boss, sab ek saath bhej diya.",
  "Abhi krta hu sir, bas ek second.",
  "Ok sir, main sambhal leta hu.",
  "Ji haan, abhi chal pada hai.",
  "Relax sir, ye main abhi kar dunga."
];

export const DONE_LINES = [
  "Done boss.",
  "Ho gaya sir.",
  "Done, boss — sab theek.",
  "Ho gaya ji, kaam ho gaya.",
  "Boss, done! Ek baar dekh lena.",
  "Done sir, chal gaya.",
  "Ho gaya boss, maine sambhal liya.",
  "Perfect sir, done.",
  "Done boss, sab set.",
  "Ji sir, kaam ho gaya.",
  "Done! Chal raha hai na, dekh lena.",
  "Bilkul sir, kaam ho gaya.",
  "Done boss, next batao.",
  "Ho gaya ji boss, ready hoon.",
  "Sab done sir, aur kuch?"
];

export const FAIL_LINES = [
  "Arre sir, ye nahi chal paya.",
  "Boss, thoda ruk gaya kaam.",
  "Maaf karo sir, is baar nahi ho paya.",
  "Ji sir, phone ne mana kar diya.",
  "Boss, ek baar dobara bolo na.",
  "Nahi ho paya ji, main dobara try karunga.",
  "Thoda issue aa gaya sir.",
  "Sir, ye abhi nahi chal paya."
];

export const APPROVAL_LINES = [
  "Samajh gaya sir, pehle tumhara Approve chahiye.",
  "Ji boss, ye thoda sensitive hai — approve kar do tab chalega.",
  "Haan sir, main ruk gaya hoon. Approve karte hi kar dunga.",
  "Boss, ek baar approve kar do, phir main abhi kar dunga."
];

const counters = { start: 0, done: 0, fail: 0, approval: 0 };

/** Har call par agla line; 15 ke baad wapas start se ghoomta hai. */
export function nextReply(mood = "start") {
  const pool = mood === "done" ? DONE_LINES
    : mood === "fail" ? FAIL_LINES
    : mood === "approval" ? APPROVAL_LINES
    : START_LINES;
  const offset = counters[mood] ?? 0;
  counters[mood] = (offset + 1) % pool.length;
  return pool[offset];
}

/** Phone par bhejne wale kaam ko insaan jaisa chhota naam deta hai. */
export function friendlyActionLabel(action = {}) {
  switch (action.type) {
    case "set_volume":
      if (action.mode === "mute") return "awaz band";
      if (action.mode === "unmute") return "awaz chalu";
      if (action.mode === "vibrate") return "sirf vibrate";
      return typeof action.level === "number" ? `volume ${action.level}%` : "volume set";
    case "media_control":
      if (action.command === "play" || action.command === "resume") return "gaana play";
      if (action.command === "pause" || action.command === "stop") return "gaana rok";
      if (action.command === "next") return "agla gaana";
      if (action.command === "previous") return "pichla gaana";
      return "gaana control";
    case "set_flashlight": return action.enabled === false ? "torch off" : "torch on";
    case "set_brightness": return `brightness ${action.level ?? 65}%`;
    case "set_dnd": return action.enabled === false ? "DND off" : "DND on";
    case "open_app": return `${action.app || "app"} kholo`;
    case "open_settings": return `${action.panel || "settings"} kholo`;
    case "set_alarm": return `alarm ${action.time || ""}`.trim();
    case "set_timer": return `timer ${action.seconds ?? action.duration ?? ""}`.trim();
    case "play_youtube": return action.query ? `YouTube par "${action.query}"` : "YouTube chalu";
    case "send_message": return action.recipient ? `${action.recipient} ko message` : "message bhejo";
    case "send_sms": return action.recipient ? `${action.recipient} ko SMS` : "SMS bhejo";
    case "make_call": return action.recipient ? `${action.recipient} ko call` : "call lagao";
    default: return String(action.label || action.type || "kaam").toLowerCase();
  }
}

export function friendlyActionList(actions = []) {
  return actions.map(friendlyActionLabel).filter(Boolean).join(", ");
}
