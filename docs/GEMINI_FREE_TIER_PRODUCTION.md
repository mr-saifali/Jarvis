# Gemini free-tier production runbook

Approved scope: 2026-12-18, production using the existing Vercel `GEMINI_API_KEY`, strict local caps, and one user-side authenticated model test. The user confirmed in AI Studio that the existing key's Google Cloud project is Free Tier with paid billing disabled.

Updated scope: 2026-12-22, the user approved moving production from `gemini-3.8-flash` to `gemini-3.5-flash-lite` and raising the local cap from 10 to 100 requests per day. Between 2026-12-20 and 2026-12-22 the free-tier `gemini-3.8-flash` answered 3 of the 49 calls that reached Google (24 timeouts, 16 HTTP 503, 6 HTTP 429), and its free quota was 20 requests per day.

This is a configuration and verification runbook, not proof by itself that deployment or a live model call succeeded. Deployment receipts and any later user-test result must be reported separately.

## Safety properties

- Use only `gemini-3.5-flash-lite`; no alternate provider, paid fallback, or purchase. A chat message or briefing is never retried automatically. Other model calls may make one bounded, same-provider retry for HTTP 429/5xx/network errors: at most 2 attempts (`retryAttempts` 1..3 validation unchanged), never after a timeout or an exhausted daily quota, skipped when the provider asks for a wait longer than 4s, with every attempt independently authorized and accounted by the spending guard.
- Do not read, decrypt, print, or replace the existing Vercel credential.
- Gemini 3 chat, agent, planner, and facade calls default to `low` thinking. Code callers may explicitly select `medium` or `high`.
- Text-only complex/agent routes are enabled. Vision remains disabled.
- Local estimates deliberately use the standard paid rates (`$0.30` input and `$2.50` output per 1M tokens), not an assumption that the key is free. Cache storage is excluded. Review `brain/src/llm/models.mjs` when pricing changes.
- The largest approved request reservation is 16,384 input plus 1,024 output tokens. Its local estimate is `$0.0074752`, below the `$0.05` per-request ceiling.
- Free-tier prompts/responses may be used to improve Google products. Exact RPM/RPD quota is project-specific and must be checked in AI Studio; model ID alone does not prove eligibility or quota.

## Production variables

All values below are non-secret plain Vercel variables targeted only to `production`. The existing sensitive `GEMINI_API_KEY` remains untouched.

| Key | Value |
|---|---|
| `GEMINI_FLASH_MODEL` | `gemini-3.5-flash-lite` |
| `JARVIS_LLM_MODEL` | `google:gemini-3.5-flash-lite` |
| `JARVIS_DEFAULT_LLM_PROVIDER` | `gemini` |
| `JARVIS_REMOTE_REQUEST_LIMIT_DAY` | `100` |
| `JARVIS_REMOTE_REQUEST_LIMIT_MONTH` | `1000` |
| `JARVIS_REMOTE_TOKEN_LIMIT_DAY` | `250000` |
| `JARVIS_REMOTE_TOKEN_LIMIT_MONTH` | `2000000` |
| `JARVIS_REMOTE_USD_LIMIT_REQUEST` | `0.05` |
| `JARVIS_REMOTE_USD_LIMIT_DAY` | `0.25` |
| `JARVIS_REMOTE_USD_LIMIT_MONTH` | `2.50` |
| `JARVIS_REMOTE_MAX_INPUT_TOKENS` | `16384` |
| `JARVIS_REMOTE_MAX_OUTPUT_TOKENS` | `1024` |
| `JARVIS_REMOTE_VISION_ENABLED` | `false` |
| `JARVIS_REMOTE_FRONTIER_ENABLED` | `true` |
| `JARVIS_SPENDING_EMERGENCY_STOP` | `false` |
| `JARVIS_SPENDING_LEDGER_PATH` | `/tmp/jarvis-spending-ledger.json` |
| `JARVIS_BUDGET_DAILY_USD` | `0.25` |
| `JARVIS_BUDGET_MONTHLY_USD` | `2.50` |
| `JARVIS_BUDGET_HARD_STOP` | `true` |

The token and USD values follow from the 100-request cap: the guard reserves about 1,900 tokens and `$0.002` for an ordinary chat message, so the earlier token cap would stop at roughly 11 messages a day and the earlier USD cap at roughly 53. The request and token values are the code's absolute ceilings (`SPENDING_ABSOLUTE_LIMITS`); higher values block every call as invalid configuration.

`JARVIS_REMOTE_LLM_ENABLED` is first deployed as `false` for a staged configuration check, then changed to `true` only for the final approved activation deployment.

## Ledger and cap limitations

The default ledger path is inside the deployed project directory, which is not writable on Vercel. `/tmp` is used instead. It is writable but ephemeral and isolated per serverless instance. Therefore these local request/token/USD limits are **not persistent, distributed, or global billing caps**. Multiple instances can have independent ledgers. Google project quota and the confirmed billing-disabled Free Tier project are the outer limits; Jarvis does not verify Google's invoice or balance.

The separate legacy trace budgets are also local estimates, not a provider invoice. No distributed spending enforcement is claimed.

## Local verification receipt

- Focused Gemini/planner/agent/LLM/spending suite: **68/68 passing**, log `/tmp/jarvis-gemini3-related-production-final.tap`.
- Full Brain suite via `cd brain && npm test`: **213/213 passing**, log `/tmp/jarvis-gemini3-full-production-final.tap`.
- Brain source, API, and test `.mjs` syntax checks: exit 0, log `/tmp/jarvis-gemini3-syntax-production-final.txt`.
- These are local/mocked checks, not a live provider result.

## Activation order

1. Run focused and full local/mocked suites plus syntax/diff checks.
2. Open a new PR from `arena/00c7a99e-jarvis` to `main`; do not reuse merged PR #47. Merge only the reviewed compatibility commit(s).
3. Create the non-secret production variables with remote enablement set to `false` and deploy `main` to production.
4. Verify the staged deployment ID, commit, READY/PROMOTED state, alias, and metadata. A READY build is not model verification.
5. Change only `JARVIS_REMOTE_LLM_ENABLED` to `true` and create the final production deployment from the same reviewed `main` commit.
6. Verify public health and Vercel metadata. The available agent session has no authenticated production app credential, so the final model request must be made by the user from the paired app. Do not ask for or paste credentials in chat.

For the user-side test, send a minimal ordinary chat message such as `Hello` from the paired app. Confirm that the answer returns successfully and that available model/status details name `gemini-3.5-flash-lite`. Until that result is reported, live Gemini success remains unverified.

## Rollback

Set `JARVIS_REMOTE_LLM_ENABLED=false` and redeploy the same production commit to stop new remote model requests while retaining deterministic/local features. The operator-only spending emergency-stop route remains available. A full code rollback requires a separate explicit decision and redeployment of the prior production commit; do not perform it implicitly.

To return to the 2026-12-18 configuration, set `GEMINI_FLASH_MODEL=gemini-3.8-flash` and `JARVIS_LLM_MODEL=google:gemini-3.8-flash`, restore the caps to 10/100 requests, 20,000/100,000 tokens and `$0.10`/`$0.50` (day/month, both USD pairs), and redeploy. Variable changes apply only to new deployments.

## Official references

- Model and Free Tier pricing: https://ai.google.dev/gemini-api/docs/models/gemini-3.5-flash-lite (previously https://ai.google.dev/gemini-api/docs/models/gemini-3.8-flash)
- Billing tiers and project status: https://ai.google.dev/gemini-api/docs/billing
- Project-specific rate limits: https://ai.google.dev/gemini-api/docs/rate-limits
- Compatibility and thought signatures: https://ai.google.dev/gemini-api/docs/whats-new-gemini-3.8 and https://ai.google.dev/gemini-api/docs/generate-content/thought-signatures

## Rate-limit behaviour (v3.11.2)

- Failed attempts are not free: a timeout, 429 or 503 uses one request of the
  local daily cap, and Google counts failed requests against its quota too.
- An ordinary chat message therefore makes exactly one model request. When
  keywords cannot tell a command from conversation, that request also offers a
  `run_phone_command` tool, so the same call either answers or hands the user's
  own words to the command planner. A command the deterministic planner cannot
  resolve still needs its own planning request.
- Provider HTTP 429 responses are normalised to a `ModelUnavailable` with
  `code: "RATE_LIMITED"`, the original HTTP `status`, and `retryAfterMs` parsed
  from the `Retry-After` header or Gemini's `RetryInfo.retryDelay` (capped at
  60s). A 429 for an exhausted per-day quota is `QUOTA_EXCEEDED` instead, with
  `resetAt` set to Gemini's next reset (midnight Pacific). 503 responses use
  `PROVIDER_UNAVAILABLE`; network/timeouts use `PROVIDER_UNREACHABLE` /
  `PROVIDER_TIMEOUT`.
- Local `*_DAY_LIMIT` / `*_MONTH_LIMIT` errors carry `resetAt`: when enough
  requests leave the rolling 24-hour or 30-day window for this one to fit.
- The raw provider message stays in traces and logs (`safeErrorDetail`). The
  phone reply names the actual cause (local cap, provider daily quota, short rate
  limit, busy provider or timeout) and states the reset time when it is known.
  Only a short rate limit says to try again in a minute. The Android card uses
  matching titles.
- The Android app waits 45s for a chat reply, longer than the 30s model timeout,
  so a slow answer that already used a request is not thrown away.
- The tool-calling agent returns `error: "rate_limited"` (with `retryable:
  true`) instead of pretending a final answer was reached.

## Chat timing and "could not confirm submission"

- Chat runs on Flash-Lite, which now defaults to `thinkingLevel: "minimal"` (its
  own default). Other Gemini 3 models keep `low`. Callers can still pass an
  explicit supported level; Flash-Lite also accepts `low`, `medium` and `high`.
- `/api/chat/session` writes `chat:start` and `chat:done` (or `chat:failed`) rows
  to `jarvis_logs` with the round-trip `ms`, the message length and the error
  code — never the message text. If a phone reports "I could not confirm
  submission" and no `chat:start` row exists for that moment, the request never
  reached the Brain and the fault is on the phone/network side. If `chat:start`
  exists without `chat:done`, the Brain was still working when the phone hung up
  (the app reads with a 45 s timeout).

## What rides along with every prompt

A chat message sends one request. Its body is roughly: system instruction
(persona + operator line + memory block), the last few turns of history, the new
message, and — only when the message might be a phone command — one tool
declaration. Measured on the real code with 6 turns of history and 4 memories:
about 2.4k characters (~600 tokens); a first message with no history is about
1.1k characters (~275 tokens).

Budgets that keep that small, and tests that fail if they creep back:

| Part | Budget |
| --- | --- |
| Chat persona | one short block; the long persona text stays out of per-message calls |
| Operator line | `name` + `language` only |
| Memory block | 4 memories, 600 characters (`buildContext`) |
| History | last 6 turns, each clipped to 240 characters |
| Tool declaration | `run_phone_command` only, offered only when the message may be a command |

### Per-message prompt tiers (`brain/src/chat/prompt-plan.mjs`)

The same package is no longer sent with every message. A deterministic, free
look at the user's own words picks the smallest package that can answer:

| Message kind | Persona | History | Memories | Tool |
| --- | --- | --- | --- | --- |
| small talk (`thanks`, `theek hai bhai`) | one line | none | none | only if the caller offers it |
| fresh question | full | 2 turns | none | no |
| follow-up (`iska`, `aur`, `uska`, <= 3 words) | full | 6 turns | none | no |
| anything about the user (`mujhe`, `mera`, `yaad`) | full | 2–6 turns | 3 memories / 400 chars | no |
| phone command | local planner, usually zero model tokens; unresolved commands use the planner prompt (~357 tokens) |

## Free tier now: local caps off

The Gemini free tier is capped by Google, not by us, so the owner asked for the
local day/month ceilings to stay out of the way until a paid key is added.

- `JARVIS_REMOTE_HARD_CAPS=false` turns the four request/token ceilings and the
  two USD ceilings into "unlimited". Per-request ceilings (`maxInputTokens`,
  `maxOutputTokens`, `usdPerRequest`) and the emergency stop still apply, and the
  ledger still records every request.
- `/api/spending/status` then reports `capsEnabled: false` and `null` for each
  window limit and remaining value.
- To put caps back when a paid key arrives: remove or set
  `JARVIS_REMOTE_HARD_CAPS=true`, then set `JARVIS_REMOTE_REQUEST_LIMIT_DAY`,
  `_MONTH`, `JARVIS_REMOTE_TOKEN_LIMIT_DAY`, `_MONTH`,
  `JARVIS_REMOTE_USD_LIMIT_DAY`, `_MONTH` (max allowed: 100 requests/day,
  1,000/month, 250,000 tokens/day, 2,000,000/month, $25/day, $100/month).
  Env changes only take effect in a new deployment.
- The legacy trace budget (`JARVIS_BUDGET_DAILY_USD` / `_MONTHLY_USD`, hard stop
  on by default) is separate from the guard and is raised to $25 / $100 while
  the free tier is in use.
