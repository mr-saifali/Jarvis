# Gemini 3.8 compatibility and safe-preview runbook

Checkpoint: 2026-12-18
Target model: `gemini-3.8-flash`
Authorized scope: compatibility code, local/mocked verification, and Vercel **preview only**. Production, paid/live provider calls, secret decryption, and remote-spending opt-in are outside this checkpoint.

## What changed

- Added shared Gemini compatibility helpers in `brain/src/llm/providers/gemini-compat.mjs` and used them from both the normalized provider facade and the legacy provider router.
- For Gemini 3 model IDs, request generation omits legacy `temperature` sampling and accepts only `low`, `medium`, or `high` thinking levels. Chat, agent, planner, and facade calls default to `low` for free-tier-friendly usage; callers can explicitly override `medium` or `high`. Final prefilled model turns are rejected locally.
- Legacy Gemini models retain their previous temperature behavior.
- Gemini tool calling now makes one generateContent request instead of the former duplicate-request flow.
- Original model `parts` are retained as server-side, in-memory `geminiContent`, including part order and `thoughtSignature` fields. Thought-summary text is not exposed as the visible answer.
- Gemini 3 function responses must match the preceding call's ID and name. Parallel responses retain their order in one user turn. Missing raw model history stops the agent before executing a tool.
- Candidate and thinking tokens are included exactly once in normalized usage and spending settlement. Unknown model prices still use the conservative local estimate; this is not a provider invoice or a distributed billing cap.
- The managed planner uses the shared response parser so thought-summary parts cannot corrupt its JSON payload.

Raw thought signatures are not intentionally written to chat sessions, traces, logs, or client responses. They remain only in the agent's transient request history. Existing sensitive-tool approval stops are unchanged.

## Authoritative configuration route

The deployed `/api/llm/chat` and `/api/chat` paths call `getRouter()`, which uses `ProviderRouter.fromEnv()`. Its Gemini model setting is `GEMINI_FLASH_MODEL || GEMINI_MODEL`. The managed planner also reads `GEMINI_FLASH_MODEL` directly. Therefore the preview rollout uses the explicit key:

```dotenv
GEMINI_FLASH_MODEL=gemini-3.8-flash
```

Scope that variable to **preview** and, where supported, the branch `arena/00c7a99e-jarvis`. Do not apply it to production.

The separate `JARVIS_LLM_MODEL` / `JARVIS_LLM_*_MODEL` facade routes are not rewritten by this variable and are not changed by this rollout. Credentials and a model ID alone still do not authorize inference.

## Verification receipt

- Focused Gemini/planner/agent/LLM/spending run: **68/68 passing**, log `/tmp/jarvis-gemini3-related-production-final.tap`.
- Full Brain run via `cd brain && npm test`: **213/213 passing**, log `/tmp/jarvis-gemini3-full-production-final.tap`.
- `brain/test/gemini-3.test.mjs` contains nine mocked regression tests covering request parameters, invalid thinking levels, single-fetch tool calls, parallel signature/order preservation, matching function-response IDs/names, missing-history fail-closed behavior, normalized facade calls, thought-summary filtering, streaming, thinking-token accounting, planner JSON, and agent history.

These are local/mocked results only. They do **not** prove that the deployed Google key can access this model, that Vercel preview inference works, that Android compiled locally, or that a physical device was tested. No real Gemini/Arena paid call or live smoke test was made for this checkpoint.

## Preview safety and rollback

At the pre-rollout metadata check, the project had no `GEMINI_FLASH_MODEL` variable. Its Gemini credential was production-only, and preview remote-spending opt-in/positive budgets were absent. Consequently, adding only the branch-scoped model ID does not enable preview inference. Do not decrypt/copy the production key or enable spending to make the preview appear successful; those need separate explicit authorization.

A deployment ID or READY build state is not a live model verification. Production must remain on `main` and must not be promoted from this branch.

To roll back the configuration, remove only the branch-scoped preview `GEMINI_FLASH_MODEL` variable and redeploy the previous preview commit. Do not promote or merge this branch as part of rollback.

Any later live test requires a separately authorized preview-only credential, deliberate positive request/token/USD limits, and a minimal non-sensitive request. No credential should be pasted into chat or committed to Git.

## Official references

- Gemini 3.8 migration: https://ai.google.dev/gemini-api/docs/whats-new-gemini-3.8
- Thought signatures: https://ai.google.dev/gemini-api/docs/generate-content/thought-signatures
- Thinking: https://ai.google.dev/gemini-api/docs/thinking
- Models: https://ai.google.dev/gemini-api/docs/models
