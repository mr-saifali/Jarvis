/**
 * JARVIS X — Verification.
 *
 * Plan → validate → execute ke baad ye step check karta hai ki action ka asar
 * phone par waqai pada ya nahi. Sirf wo actions verify hote hain jinka natija
 * telemetry se padha ja sakta hai; baaki "unverifiable" rahenge (queue hunge).
 *
 * Verification kabhi bhi execution ko rokti nahi — wo sirf report karti hai.
 */

const hasMessage = (needle) => (messages) =>
  Array.isArray(messages) &&
  messages.some((m) => String(m.text || "").toLowerCase().includes(String(needle).toLowerCase()));

const hasAlarm = (time) => (alarms) =>
  Array.isArray(alarms) && alarms.some((a) => a?.time === time);

/** action type → telemetry expectations. `value` ya toh literal hai ya predicate fn. */
const EXPECT = {
  set_dnd: (a) => ({ dnd: Boolean(a.enabled) }),
  set_flashlight: (a) => ({ flashlight: Boolean(a.enabled) }),
  set_brightness: (a) => (typeof a.level === "number" ? { brightness: a.level } : {}),
  set_volume: (a) => {
    if (a.mode === "mute") return { volume: 0 };
    if (typeof a.level === "number") return { volume: a.level };
    return {};
  },
  set_battery_saver: (a) => ({ batterySaver: a.enabled !== false }),
  open_app: (a) => (a.app ? { activeApp: a.app } : {}),
  open_settings: (a) => (a.panel ? { activeApp: `Settings: ${a.panel}` } : {}),
  open_quick_settings: () => ({ activeApp: expectQuickSettings() }),
  navigate_home: () => ({ activeApp: "Launcher" }),
  navigate_back: () => ({ activeApp: "Launcher" }),
  lock_screen: () => ({ locked: true }),
  set_alarm: (a) => (a.time ? { alarms: hasAlarm(a.time) } : {}),
  send_message: (a) => (a.message ? { screenMessages: hasMessage(a.message) } : {}),
  send_sms: (a) => (a.message ? { screenMessages: hasMessage(a.message) } : {}),
  reply_notification: (a) => (a.message ? { screenMessages: hasMessage(a.message) } : {})
};

function expectQuickSettings() {
  return "Settings: Quick Settings";
}

/**
 * Execute ke baad phone ki nayi telemetry se plan ke actions verify karo.
 * @param {object} device device jo execute hua (telemetry ke saath)
 * @param {Array} actions execute kiye gaye actions
 * @returns {{checks: Array, verified: number, failed: number, unverifiable: number}}
 */
export function verifyActions(device, actions) {
  const tel = device?.telemetry || {};
  const checks = [];
  let unverifiable = 0;

  for (const action of actions || []) {
    const expect = EXPECT[action?.type];
    if (!expect) {
      unverifiable += 1;
      continue;
    }
    let wanted;
    try {
      wanted = expect(action);
    } catch {
      unverifiable += 1;
      continue;
    }
    for (const [key, want] of Object.entries(wanted)) {
      if (want === undefined) continue;
      const got = tel[key];
      const ok = typeof want === "function" ? Boolean(want(got)) : got === want;
      checks.push({
        type: action.type,
        key,
        expected: typeof want === "function" ? "pattern" : want,
        actual: got === undefined ? null : got,
        ok
      });
    }
  }

  const verified = checks.filter((c) => c.ok).length;
  return {
    checks,
    verified,
    failed: checks.length - verified,
    unverifiable,
    ok: checks.length > 0 && checks.every((c) => c.ok)
  };
}

/** Verification ka chhota sa summary — user ko dikhane ke liye. */
export function verificationSummary(verification) {
  if (!verification) return "";
  const { checks, verified, failed, unverifiable } = verification;
  if (!checks.length) return `Verified ${verified}/${checks.length} · ${unverifiable} unverifiable`;
  const bad = checks.filter((c) => !c.ok).map((c) => `${c.type} (${c.key})`);
  const head = failed === 0 ? `Verified ${verified}/${checks.length}` : `Verify: ${verified}/${checks.length} ok`;
  return bad.length ? `${head} · failed: ${bad.join(", ")}` : `${head} · ${unverifiable} unverifiable`;
}
