/**
 * MARCUS X — Tool registry.
 * Model sirf in tools me se choose kar sakta hai; har tool ka schema, risk aur
 * deterministic validator hai. Model kabhi bhi arbitrary action nahi bhej sakta.
 */

const bad = (message) => Object.assign(new Error(message), { status: 400 });
const str = (v, max = 300) => (typeof v === "string" ? v.trim().slice(0, max) : "");
const num = (v, min, max, fallback) => {
  const n = Number(v);
  if (!Number.isFinite(n)) return fallback;
  return Math.max(min, Math.min(max, n));
};

import { PIP_PACKAGE_RE, NPM_PACKAGE_RE } from "../sandbox/terminal.mjs";

const parsePackages = (value, pattern, label) => {
  if (value === undefined || value === null) return [];
  if (!Array.isArray(value)) throw bad(`${label}Packages must be an array of package names.`);
  const out = [];
  for (const raw of value) {
    const name = String(raw ?? "").trim();
    if (!name) continue;
    if (name.length > 120 || !pattern.test(name)) {
      throw bad(`Invalid ${label} package: ${name.slice(0, 60)}. Use a plain registry package name like "requests" or "lodash" (no URLs).`);
    }
    if (!out.includes(name)) out.push(name);
  }
  if (out.length > 10) throw bad(`At most 10 ${label} packages per sandbox run.`);
  return out;
};

function base(type, label, fields = {}, requiresUnlock = false) {
  return { type, label, requiresUnlock, ...fields };
}

const DEFINITIONS = {
  set_dnd: {
    description: "Turn Do Not Disturb on or off.",
    parameters: { type: "object", properties: { enabled: { type: "boolean" } }, required: ["enabled"] },
    risk: "safe",
    idempotent: true,
    build: (a) => base("set_dnd", `Do Not Disturb: ${a.enabled ? "on" : "off"}`, { enabled: Boolean(a.enabled) })
  },
  set_flashlight: {
    description: "Turn the torch/flashlight on or off.",
    parameters: { type: "object", properties: { enabled: { type: "boolean" } }, required: ["enabled"] },
    risk: "safe",
    idempotent: true,
    build: (a) => base("set_flashlight", `Flashlight: ${a.enabled ? "on" : "off"}`, { enabled: Boolean(a.enabled) })
  },
  set_brightness: {
    description: "Set screen brightness percentage (5-100).",
    parameters: { type: "object", properties: { level: { type: "number", minimum: 5, maximum: 100 } }, required: ["level"] },
    risk: "safe",
    idempotent: true,
    build: (a) => base("set_brightness", `Brightness: ${num(a.level, 5, 100, 50)}%`, { level: num(a.level, 5, 100, 50) })
  },
  set_volume: {
    description: "Set media volume percentage (0-100) or mute/unmute/vibrate.",
    parameters: {
      type: "object",
      properties: {
        level: { type: "number", minimum: 0, maximum: 100 },
        mode: { type: "string", enum: ["level", "mute", "unmute", "vibrate"] }
      }
    },
    risk: "safe",
    idempotent: true,
    build: (a) => {
      const mode = ["mute", "unmute", "vibrate"].includes(a.mode) ? a.mode : "level";
      if (mode !== "level") return base("set_volume", `Volume: ${mode}`, { mode });
      const level = num(a.level, 0, 100, 60);
      return base("set_volume", `Volume: ${level}%`, { mode: "level", level });
    }
  },
  media_control: {
    description: "Control media playback.",
    parameters: { type: "object", properties: { command: { type: "string", enum: ["play", "pause", "next", "previous"] } }, required: ["command"] },
    risk: "safe",
    idempotent: false,
    build: (a) => base("media_control", `Media: ${a.command}`, { command: a.command })
  },
  set_alarm: {
    description: "Set an alarm at an absolute local time (HH:MM, 24h).",
    parameters: {
      type: "object",
      properties: { time: { type: "string", pattern: "^([01]?\\d|2[0-3]):[0-5]\\d$" }, label: { type: "string" } },
      required: ["time"]
    },
    risk: "safe",
    idempotent: false,
    build: (a) => {
      const time = str(a.time, 5);
      if (!/^([01]?\d|2[0-3]):[0-5]\d$/.test(time)) throw bad("Alarm time must be HH:MM (24h).");
      return base("set_alarm", `Alarm: ${time}`, { time, alarmLabel: str(a.label, 80) || "Marcus Alarm" }, true);
    }
  },
  set_timer: {
    description: "Start a timer for a number of seconds.",
    parameters: { type: "object", properties: { seconds: { type: "number", minimum: 1, maximum: 86400 }, label: { type: "string" } }, required: ["seconds"] },
    risk: "safe",
    idempotent: false,
    build: (a) => {
      const seconds = num(a.seconds, 1, 86400, 60);
      return base("set_timer", `Timer: ${seconds}s`, { seconds, timerLabel: str(a.label, 80) || "Marcus Timer" }, true);
    }
  },
  notify: {
    description: "Show a local notification on the phone.",
    parameters: { type: "object", properties: { message: { type: "string" }, title: { type: "string" } }, required: ["message"] },
    risk: "safe",
    idempotent: false,
    build: (a) => {
      const message = str(a.message, 300);
      if (!message) throw bad("notify needs a message.");
      return base("notify", `Notify: ${message}`, { message, title: str(a.title, 80) || "MARCUS" });
    }
  },
  speak_tts: {
    description: "Speak text aloud with Marcus voice.",
    parameters: { type: "object", properties: { text: { type: "string" } }, required: ["text"] },
    risk: "safe",
    idempotent: false,
    build: (a) => {
      const text = str(a.text, 500);
      if (!text) throw bad("speak_tts needs text.");
      return base("speak_tts", `Speak: ${text}`, { text });
    }
  },
  copy_clipboard: {
    description: "Copy text to the phone clipboard.",
    parameters: { type: "object", properties: { text: { type: "string" } }, required: ["text"] },
    risk: "safe",
    idempotent: true,
    build: (a) => {
      const text = str(a.text, 1000);
      if (!text) throw bad("copy_clipboard needs text.");
      return base("copy_clipboard", "Copy to clipboard", { text });
    }
  },
  take_screenshot: {
    description: "Take a screenshot. Requires explicit approval because screen content can be sensitive.",
    parameters: { type: "object", properties: {} },
    risk: "sensitive",
    idempotent: false,
    build: () => base("take_screenshot", "Take screenshot")
  },
  take_photo: {
    description: "Take a photo with the phone camera (front selfie by default, or back camera) and save it to the phone gallery. Requires explicit approval.",
    parameters: {
      type: "object",
      properties: { camera: { type: "string", enum: ["front", "back"] } }
    },
    risk: "sensitive",
    idempotent: false,
    build: (a) => {
      const camera = a.camera === "back" ? "back" : "front";
      return base("take_photo", `Take photo with ${camera} camera`, { camera }, true);
    }
  },
  ring_phone: {
    description: "Ring the phone loudly to find it.",
    parameters: { type: "object", properties: { message: { type: "string" } } },
    risk: "safe",
    idempotent: false,
    build: (a) => base("ring_phone", "Ring phone", { message: str(a.message, 200) || "Marcus is locating your phone" })
  },
  set_battery_saver: {
    description: "Open Android battery-saver settings for a manual toggle; ordinary apps cannot reliably switch it silently.",
    parameters: { type: "object", properties: { enabled: { type: "boolean" } }, required: ["enabled"] },
    risk: "safe",
    idempotent: false,
    build: () => base("open_settings", "Open battery saver settings — toggle manually", { panel: "battery" }, true)
  },
  open_settings: {
    description: "Open a system settings screen (read-only; does not toggle anything).",
    parameters: { type: "object", properties: { panel: { type: "string", enum: ["wifi", "bluetooth", "sound", "battery"] } }, required: ["panel"] },
    risk: "safe",
    idempotent: false,
    build: (a) => base("open_settings", `Open ${a.panel} settings`, { panel: a.panel }, true)
  },
  open_app: {
    description: "Open an installed app by name.",
    parameters: { type: "object", properties: { app: { type: "string" } }, required: ["app"] },
    risk: "safe",
    idempotent: false,
    build: (a) => {
      const app = str(a.app, 80);
      if (!app) throw bad("open_app needs an app name.");
      return base("open_app", `Open ${app}`, { app }, true);
    }
  },
  open_url: {
    description: "Open a URL in the browser.",
    parameters: { type: "object", properties: { url: { type: "string" } }, required: ["url"] },
    risk: "safe",
    idempotent: false,
    build: (a) => {
      const url = str(a.url, 500);
      if (!/^https?:\/\//i.test(url)) throw bad("open_url needs an http(s) URL.");
      return base("open_url", `Open ${url}`, { url }, true);
    }
  },
  navigate_maps: {
    description: "Start Google Maps navigation to a destination.",
    parameters: { type: "object", properties: { destination: { type: "string" } }, required: ["destination"] },
    risk: "safe",
    idempotent: false,
    build: (a) => {
      const destination = str(a.destination, 200);
      if (!destination) throw bad("navigate_maps needs a destination.");
      return base("navigate_maps", `Navigate to ${destination}`, { destination }, true);
    }
  },
  play_youtube: {
    description: "Search YouTube for a query.",
    parameters: { type: "object", properties: { query: { type: "string" } }, required: ["query"] },
    risk: "safe",
    idempotent: false,
    build: (a) => {
      const query = str(a.query, 200);
      if (!query) throw bad("play_youtube needs a query.");
      return base("play_youtube", `YouTube: ${query}`, { query }, true);
    }
  },
  ui_tap: {
    description: "Tap a visible UI element by its label/text. Requires explicit approval.",
    parameters: { type: "object", properties: { target: { type: "string" } }, required: ["target"] },
    risk: "sensitive",
    idempotent: false,
    build: (a) => {
      const target = str(a.target, 120);
      if (!target) throw bad("ui_tap needs a target.");
      return base("ui_tap", `Tap "${target}"`, { target }, true);
    }
  },
  ui_scroll: {
    description: "Scroll the current screen up or down. Requires explicit approval.",
    parameters: { type: "object", properties: { direction: { type: "string", enum: ["up", "down"] } }, required: ["direction"] },
    risk: "sensitive",
    idempotent: false,
    build: (a) => base("ui_scroll", `Scroll ${a.direction}`, { direction: a.direction }, true)
  },
  open_quick_settings: {
    description: "Open the quick settings shade.",
    parameters: { type: "object", properties: {} },
    risk: "safe",
    idempotent: false,
    build: () => base("open_quick_settings", "Open Quick Settings")
  },
  open_notifications: {
    description: "Open the notifications shade.",
    parameters: { type: "object", properties: {} },
    risk: "safe",
    idempotent: false,
    build: () => base("open_notifications", "Open notifications")
  },
  navigate_home: {
    description: "Press the Home button.",
    parameters: { type: "object", properties: {} },
    risk: "safe",
    idempotent: false,
    build: () => base("navigate_home", "Go home", {}, true)
  },
  navigate_back: {
    description: "Press the Back button.",
    parameters: { type: "object", properties: {} },
    risk: "safe",
    idempotent: false,
    build: () => base("navigate_back", "Go back", {}, true)
  },
  lock_screen: {
    description: "Lock the screen. Requires explicit approval because it interrupts the current session.",
    parameters: { type: "object", properties: {} },
    risk: "sensitive",
    idempotent: true,
    build: () => base("lock_screen", "Lock screen")
  },
  summarize_notifications: {
    description: "Summarize unread notifications (cloud step). Requires approval because notification content is private.",
    parameters: { type: "object", properties: {} },
    risk: "sensitive",
    idempotent: true,
    build: () => base("summarize_notifications", "Summarize notifications")
  },
  save_to_vault: {
    description: "Save a note to the Marcus cloud vault. Requires approval before private content is stored.",
    parameters: { type: "object", properties: { title: { type: "string" }, content: { type: "string" } }, required: ["title"] },
    risk: "sensitive",
    idempotent: true,
    build: (a) => base("save_to_vault", `Save to vault: ${str(a.title, 120)}`, {
      title: str(a.title, 120),
      content: str(a.content, 2000),
      destination: "Marcus"
    })
  },
  // --- sensitive: hamesha confirmation ---
  send_message: {
    description: "Send a chat message (WhatsApp/Telegram/etc.) to a contact. Requires approval.",
    parameters: {
      type: "object",
      properties: { app: { type: "string" }, recipient: { type: "string" }, message: { type: "string" } },
      required: ["recipient", "message"]
    },
    risk: "sensitive",
    requiresConfirm: true,
    idempotent: false,
    build: (a) => {
      const recipient = str(a.recipient, 120);
      const message = str(a.message, 1000);
      if (!recipient || !message) throw bad("send_message needs recipient and message.");
      return base("send_message", `Message ${recipient}: ${message.slice(0, 60)}`, {
        app: str(a.app, 60) || "WhatsApp",
        recipient,
        message
      }, true);
    }
  },
  send_sms: {
    description: "Send an SMS. Requires approval.",
    parameters: { type: "object", properties: { recipient: { type: "string" }, message: { type: "string" } }, required: ["recipient", "message"] },
    risk: "sensitive",
    requiresConfirm: true,
    idempotent: false,
    build: (a) => {
      const recipient = str(a.recipient, 40);
      const message = str(a.message, 500);
      if (!recipient || !message) throw bad("send_sms needs recipient and message.");
      return base("send_sms", `SMS ${recipient}: ${message.slice(0, 60)}`, { recipient, message });
    }
  },
  make_call: {
    description: "Place a phone call. Requires approval.",
    parameters: { type: "object", properties: { recipient: { type: "string" } }, required: ["recipient"] },
    risk: "sensitive",
    requiresConfirm: true,
    idempotent: false,
    build: (a) => {
      const recipient = str(a.recipient, 40);
      if (!recipient) throw bad("make_call needs a recipient.");
      return base("make_call", `Call ${recipient}`, { recipient });
    }
  },
  run_sandbox_command: {
    description: "Run bash commands or a short program inside an isolated ephemeral sandbox — like a fresh Linux machine for this one run: multi-line shell scripts (cd, &&, heredocs, pipes) work, but files and installed packages never persist to the next run, so install dependencies and run your code in the SAME call. Optionally request pipPackages/npmPackages (plain registry names only, max 10 each): they are installed first and network is enabled only for that install step (it stays off otherwise); install runs may use up to 120 seconds, plain runs 30 seconds. Use this when the user asks you to run code, execute a command or script, install a package and use it, test a snippet, or check a result by actually running it. Requires approval before it runs.",
    parameters: {
      type: "object",
      properties: {
        command: { type: "string", description: "The exact bash command/script to execute after any installs." },
        pipPackages: { type: "array", items: { type: "string" }, maxItems: 10, description: "Optional pip package names (e.g. requests, pandas>=2) installed into this run only." },
        npmPackages: { type: "array", items: { type: "string" }, maxItems: 10, description: "Optional npm package names (e.g. lodash, @scope/pkg@1.2.3) installed into this run only." },
        timeoutMs: { type: "integer", minimum: 1000, maximum: 120000, description: "Optional time limit in milliseconds (default 20000; up to 120000 when installing packages)." }
      },
      required: ["command"]
    },
    risk: "sensitive",
    requiresConfirm: true,
    idempotent: false,
    build: (a) => {
      const command = String(a.command ?? "").trim();
      if (!command) throw bad("run_sandbox_command needs a command.");
      if (command.length > 20000) throw bad("Sandbox command is too long (maximum 20000 characters).");
      if (command.includes("\u0000")) throw bad("Sandbox command contains a NUL character.");
      const pipPackages = parsePackages(a.pipPackages, PIP_PACKAGE_RE, "pip");
      const npmPackages = parsePackages(a.npmPackages, NPM_PACKAGE_RE, "npm");
      const hasInstall = pipPackages.length > 0 || npmPackages.length > 0;
      const timeoutMs = num(a.timeoutMs, 1000, hasInstall ? 120000 : 30000, hasInstall ? 90000 : 20000);
      const installNote = [
        ...pipPackages.map((name) => `pip:${name}`),
        ...npmPackages.map((name) => `npm:${name}`)
      ].join(" ");
      const params = { command, timeoutMs };
      if (pipPackages.length) params.pipPackages = pipPackages;
      if (npmPackages.length) params.npmPackages = npmPackages;
      return base("run_sandbox_command", `Run in sandbox${installNote ? ` (install ${installNote})` : ""}: ${command.slice(0, 60)}`, params);
    }
  },
  reply_notification: {
    description: "Reply to the latest notification from a sender. Requires approval.",
    parameters: { type: "object", properties: { app: { type: "string" }, sender: { type: "string" }, message: { type: "string" } }, required: ["message"] },
    risk: "sensitive",
    requiresConfirm: true,
    idempotent: false,
    build: (a) => {
      const message = str(a.message, 500);
      if (!message) throw bad("reply_notification needs a message.");
      return base("reply_notification", `Reply: ${message.slice(0, 60)}`, {
        app: str(a.app, 60) || "WhatsApp",
        sender: str(a.sender, 120) || "Sender",
        message
      });
    }
  }
};

export const TOOL_NAMES = Object.keys(DEFINITIONS);

export function toolForModel() {
  return Object.entries(DEFINITIONS).map(([name, def]) => ({
    name,
    description: def.description,
    parameters: def.parameters
  }));
}

export function isSensitiveTool(name) {
  return DEFINITIONS[name]?.risk === "sensitive";
}

/** Model ke raw tool call ko deterministic action me badlo; invalid ho to 400. */
export function validateToolCall(name, args = {}) {
  const def = DEFINITIONS[name];
  if (!def) throw bad(`Unknown tool "${name}".`);
  if (args === null || typeof args !== "object" || Array.isArray(args)) throw bad(`Tool "${name}" needs an object of arguments.`);
  const action = def.build(args);
  action.risk = def.risk;
  action.requiresConfirm = Boolean(def.requiresConfirm || def.risk === "sensitive");
  action.idempotent = Boolean(def.idempotent);
  return action;
}

/** Poore plan ke actions validate karo; Unknown/invalid hatado. */
export function validateActions(actions) {
  if (!Array.isArray(actions)) throw bad("Plan actions must be an array.");
  const out = [];
  for (const item of actions.slice(0, 12)) {
    if (!item || typeof item !== "object") continue;
    try {
      if (typeof item.tool === "string") {
        out.push(validateToolCall(item.tool, item.arguments || {}));
      } else if (typeof item.type === "string" && DEFINITIONS[item.type]) {
        out.push(validateToolCall(item.type, item));
      }
    } catch {
      // Unknown/invalid steps drop ho jaate hain; baaki plan safe rahta hai.
    }
  }
  if (!out.length) throw bad("No usable actions in plan.");
  return out;
}
