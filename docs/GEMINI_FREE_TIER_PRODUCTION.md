# Gemini 3.8 Flash free-tier production runbook

Approved scope: 2026-12-18, production using the existing Vercel `GEMINI_API_KEY`, strict local caps, and one user-side authenticated model test. The user confirmed in AI Studio that the existing key's Google Cloud project is Free Tier with paid billing disabled.

This is a configuration and verification runbook, not proof by itself that deployment or a live model call succeeded. Deployment receipts and any later user-test result must be reported separately.

## Safety properties

- Use only `gemini-3.8-flash`; no alternate provider, paid fallback, or purchase. The only retry is a bounded, same-provider transient retry for HTTP 429/503/network errors: at most 2 attempts (`retryAttempts` 1..3 validation unchanged), skipped when the provider asks for a wait longer than 4s, with every attempt independently authorized and accounted by the spending guard.
- Do not read, decrypt, print, or replace the existing Vercel credential.
- Gemini 3 chat, agent, planner, and facade calls default to `low` thinking. Code callers may explicitly select `medium` or `high`.
- Text-only complex/agent routes are enabled. Vision remains disabled.
- Local estimates deliberately use the announced 2027 standard paid rates (`$1.50` input and `$7.50` output per 1M tokens), not an assumption that the key is free. Cache storage is excluded. Review `brain/src/llm/models.mjs` when pricing changes.
- The largest approved request reservation is 16,384 input plus 1,024 output tokens. Its local estimate is `$0.032256`, below the `$0.05` per-request ceiling.
- Free-tier prompts/responses may be used to improve Google products. Exact RPM/RPD quota is project-specific and must be checked in AI Studio; model ID alone does not prove eligibility or quota.

## Production variables

All values below are non-secret plain Vercel variables targeted only to `production`. The existing sensitive `GEMINI_API_KEY` remains untouched.

| Key | Value |
|---|---|
| `GEMINI_FLASH_MODEL` | `gemini-3.8-flash` |
| `JARVIS_LLM_MODEL` | `google:gemini-3.8-flash` |
| `JARVIS_DEFAULT_LLM_PROVIDER` | `gemini` |
| `JARVIS_REMOTE_REQUEST_LIMIT_DAY` | `10` |
| `JARVIS_REMOTE_REQUEST_LIMIT_MONTH` | `100` |
| `JARVIS_REMOTE_TOKEN_LIMIT_DAY` | `20000` |
| `JARVIS_REMOTE_TOKEN_LIMIT_MONTH` | `100000` |
| `JARVIS_REMOTE_USD_LIMIT_REQUEST` | `0.05` |
| `JARVIS_REMOTE_USD_LIMIT_DAY` | `0.10` |
| `JARVIS_REMOTE_USD_LIMIT_MONTH` | `0.50` |
| `JARVIS_REMOTE_MAX_INPUT_TOKENS` | `16384` |
| `JARVIS_REMOTE_MAX_OUTPUT_TOKENS` | `1024` |
| `JARVIS_REMOTE_VISION_ENABLED` | `false` |
| `JARVIS_REMOTE_FRONTIER_ENABLED` | `true` |
| `JARVIS_SPENDING_EMERGENCY_STOP` | `false` |
| `JARVIS_SPENDING_LEDGER_PATH` | `/tmp/jarvis-spending-ledger.json` |
| `JARVIS_BUDGET_DAILY_USD` | `0.10` |
| `JARVIS_BUDGET_MONTHLY_USD` | `0.50` |
| `JARVIS_BUDGET_HARD_STOP` | `true` |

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

For the user-side test, send a minimal ordinary chat message such as `Hello` from the paired app. Confirm that the answer returns successfully and that available model/status details name `gemini-3.8-flash`. Until that result is reported, live Gemini success remains unverified.

## Rollback

Set `JARVIS_REMOTE_LLM_ENABLED=false` and redeploy the same production commit to stop new remote model requests while retaining deterministic/local features. The operator-only spending emergency-stop route remains available. A full code rollback requires a separate explicit decision and redeployment of the prior production commit; do not perform it implicitly.

## Official references

- Model and Free Tier pricing: https://ai.google.dev/gemini-api/docs/models/gemini-3.8-flash
- Billing tiers and project status: https://ai.google.dev/gemini-api/docs/billing
- Project-specific rate limits: https://ai.google.dev/gemini-api/docs/rate-limits
- Compatibility and thought signatures: https://ai.google.dev/gemini-api/docs/whats-new-gemini-3.8 and https://ai.google.dev/gemini-api/docs/generate-content/thought-signatures

## Rate-limit behaviour (v3.7.7)

- Provider HTTP 429 responses are normalised to a `ModelUnavailable` with
  `code: "RATE_LIMITED"`, the original HTTP `status`, and `retryAfterMs` parsed
  from the `Retry-After` header or Gemini's `RetryInfo.retryDelay` (capped at
  60s). 503 responses use `PROVIDER_UNAVAILABLE`; network/timeouts use
  `PROVIDER_UNREACHABLE` / `PROVIDER_TIMEOUT`.
- The raw provider message stays in traces and logs (`safeErrorDetail`); the
  phone reply is calm ("Model abhi thoda busy hai (rate limit)…") and the
  Android fallback card labels 429/budget-cap failures as "Model is briefly rate
  limited" with a short friendly line instead of an alarming error block.
- The tool-calling agent returns `error: "rate_limited"` (with `retryable:
  true`) instead of pretending a final answer was reached.