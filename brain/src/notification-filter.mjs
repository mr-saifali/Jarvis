/**
 * Notification hygiene: drop system/Spotify noise, skip repeats, and delete
 * stored notifications after RETENTION_DAYS. Runs before anything is stored.
 */
export const RETENTION_DAYS = 7;
export const DUPLICATE_WINDOW_MS = 10 * 60_000;
const PURGE_EVERY_MS = 60 * 60_000;

// Exact package names (newer APKs send them).
const NOISE_PACKAGES = new Set(["android", "com.android.systemui", "com.spotify.music", "com.spotify.lite"]);
// Display labels, for APKs that only send a label.
const NOISE_APPS = new Set(["android", "systemui", "spotify"]);

// Status lines apps post about their own background work: matched whole, so a
// real message that merely mentions one of these phrases is kept.
const STATUS_LINE = /^(?:messages is doing work in the background|checking for new (?:calls|messages)|syncing (?:new )?(?:e?mails?|messages)(?:\.\.\.|…)?)$/i;
// WhatsApp's group summary repeats messages already forwarded one by one.
const WHATSAPP_SUMMARY = /^\d+ (?:new )?messages?(?: from \d+ chats?)?$/i;

export function isNoiseNotification({ app = "", sender = "", text = "", packageName = "" } = {}) {
  const pkg = String(packageName).trim().toLowerCase();
  // A package name is authoritative: "com.linkedin.android" must not be taken
  // for the "android" system package just because its label ends that way.
  if (pkg ? NOISE_PACKAGES.has(pkg) : NOISE_APPS.has(String(app).trim().toLowerCase())) return true;
  const title = String(sender).trim();
  const body = String(text).trim();
  if (STATUS_LINE.test(title) || STATUS_LINE.test(body)) return true;
  return String(app).toLowerCase() === "whatsapp" && /^whatsapp$/i.test(title) && WHATSAPP_SUMMARY.test(body);
}

const lastPurge = new WeakMap();

/**
 * Delete expired notifications, at most hourly per server instance. A cleanup
 * failure never blocks ingestion; the next request retries it.
 */
export async function purgeExpiredNotifications(store, now = Date.now()) {
  if (now - (lastPurge.get(store) ?? -Infinity) < PURGE_EVERY_MS) return false;
  lastPurge.set(store, now);
  try {
    await store.deleteNotificationsBefore(new Date(now - RETENTION_DAYS * 86_400_000).toISOString());
    return true;
  } catch (error) {
    lastPurge.delete(store);
    console.warn(`[notifications] cleanup failed: ${error.message}`);
    return false;
  }
}
