/**
 * Owner-facing Hinglish explanations for spending-guard refusals, so the phone
 * says exactly which Vercel variable to fix instead of a raw error code.
 */
const LIMIT_VARS = {
  REQUEST_DAY_LIMIT: "JARVIS_REMOTE_REQUEST_LIMIT_DAY",
  REQUEST_MONTH_LIMIT: "JARVIS_REMOTE_REQUEST_LIMIT_MONTH",
  TOKEN_DAY_LIMIT: "JARVIS_REMOTE_TOKEN_LIMIT_DAY",
  TOKEN_MONTH_LIMIT: "JARVIS_REMOTE_TOKEN_LIMIT_MONTH",
  USD_DAY_LIMIT: "JARVIS_REMOTE_USD_LIMIT_DAY",
  USD_MONTH_LIMIT: "JARVIS_REMOTE_USD_LIMIT_MONTH"
};

function when(resetAt) {
  if (!resetAt) return "";
  const t = new Date(resetAt);
  if (Number.isNaN(t.getTime())) return "";
  return ` Limit ${t.toLocaleString("en-IN", { timeZone: "Asia/Kolkata", hour: "2-digit", minute: "2-digit", day: "numeric", month: "short" })} (IST) par khulegi.`;
}

export function spendingHint(err) {
  const code = String(err?.code || "");
  if (code === "REMOTE_LLM_DISABLED") {
    return { status: 503, message: "My lord, paid AI calls band hain. Vercel me JARVIS_REMOTE_LLM_ENABLED=true set karke redeploy kijiye." };
  }
  if (code === "REMOTE_BUDGET_NOT_CONFIGURED" || code === "SPENDING_CONFIG_INVALID") {
    return { status: 503, message: `My lord, AI budget limits adhoori hain: ${String(err.message || "").slice(0, 200)} HARNESS.md ki 'Arena quick start' wali list Vercel me daal kar redeploy kijiye.` };
  }
  if (code === "SPENDING_EMERGENCY_STOP") {
    return { status: 503, message: "My lord, emergency stop chalu hai, isliye maine koi paid AI call nahi bheji." };
  }
  if (code === "USD_REQUEST_LIMIT") {
    return { status: 429, message: "My lord, ye ek request JARVIS_REMOTE_USD_LIMIT_REQUEST se mehngi pad rahi thi, isliye nahi bheji. Woh limit thodi badha dijiye ya ARENA_MODEL ki price models.mjs me daaliye." };
  }
  if (LIMIT_VARS[code]) {
    return { status: 429, message: `My lord, aaj/is mahine ki AI limit poori ho gayi (${LIMIT_VARS[code]}).${when(err.resetAt)} Chaho to Vercel me limit badha do ya JARVIS_REMOTE_HARD_CAPS=false karke sirf Arena balance ko limit rehne do.` };
  }
  if (code === "INPUT_TOKEN_LIMIT" || code === "OUTPUT_TOKEN_LIMIT") {
    return { status: 400, message: "My lord, ye kaam ek request me bahut bada tha. Thoda chhota karke boliye." };
  }
  if (code === "SPENDING_LEDGER_BUSY" || code === "SPENDING_LEDGER_INVALID") {
    return { status: 503, message: "My lord, spending record abhi likh nahi paaya, isliye call nahi bheji. Ek baar phir boliye." };
  }
  const status = Number(err?.status || 0);
  if (err?.provider === "arena" && (status === 401 || status === 403)) {
    return { status: 503, message: "My lord, Arena ne key reject kar di. Vercel me ARENA_API_KEY check karke redeploy kijiye." };
  }
  if (err?.provider === "arena" && status === 402) {
    return { status: 503, message: "My lord, Arena account me funds khatam hain. platform.arena.ai par balance add kijiye." };
  }
  if (err?.provider === "arena" && err?.code === "MODEL_UNAVAILABLE") {
    return { status: 503, message: "My lord, ARENA_MODEL wala model aapki key par available nahi hai. platform.arena.ai ke Models page se sahi ID daaliye." };
  }
  return null;
}
