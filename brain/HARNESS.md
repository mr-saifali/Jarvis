# Marcus Harness & Genius — setup

The Harness is Marcus's full agent loop (`POST /api/agent/run`): plan → tools →
self-repair → verify → answer, with Claude / OpenAI / Hugging Face and automatic
fallback between them. Marcus Genius v4.1 adds frontier presets, an optional
critic pass, browser DOM computer-use, and persistent resumable runs.

## Arena quick start (one key, many labs)

Vercel → Project → Settings → Environment Variables, then **Redeploy**:

| Name | Value |
| --- | --- |
| `ARENA_API_KEY` | your key from platform.arena.ai → API Keys |
| `ARENA_MODEL` | optional; default `arena-auto` (router, works with tool calling and router credits; tuned for coding). For an even cheaper fixed model, pick a tool-calling ID from `GET https://api.arena.ai/v1/models` — direct models need paid/promotional all-models funds |
| `JARVIS_REMOTE_LLM_ENABLED` | `true` |
| `JARVIS_REMOTE_HARD_CAPS` | `true` for a fixed monthly bill, `false` to let only your Arena balance cap it |
| `JARVIS_REMOTE_USD_LIMIT_REQUEST` / `_DAY` / `_MONTH` | `0.10` / `0.15` / `2` for a $2/month phone-agent budget (`arena-auto` is priced in `src/llm/models.mjs` at a conservative cheap $0.30 in / $2.50 out per M; real router bills at the model that answered) |
| `JARVIS_DEFAULT_LLM_PROVIDER` / `JARVIS_LLM_MODEL` | `arena` / unset (leave `JARVIS_LLM_MODEL` unset so `ARENA_MODEL` is the single switch for normal chat, Harness and the tool agent; an Arena key defaults all three to `arena-auto` instead of Gemini) |

To keep local day/month caps instead, leave `JARVIS_REMOTE_HARD_CAPS` unset and set all of
`JARVIS_REMOTE_REQUEST_LIMIT_DAY/_MONTH`, `JARVIS_REMOTE_TOKEN_LIMIT_DAY/_MONTH`,
`JARVIS_REMOTE_USD_LIMIT_DAY/_MONTH` (ceilings 100/1000, 250k/2M, $25/$100).

With an Arena key, Arena is first in the agent loop and the default for normal chat;
other configured keys stay behind it as fallback (`JARVIS_AGENT_PROVIDERS` /
`JARVIS_DEFAULT_LLM_PROVIDER` override). Check `GET /api/agent/harness/status`:
`readiness.ready` must be `true`; `readiness.problems` names any missing variable.
On Vercel the spending ledger lives in the instance temp dir, so local caps count per warm
instance, not globally.

## Vercel → Project → Settings → Environment Variables

Models (set at least one pair; keys stay on Vercel, never in the app or repo):

| Name | Example |
| --- | --- |
| `ANTHROPIC_API_KEY` | your Anthropic key |
| `ANTHROPIC_MODEL` | e.g. `claude-opus-5-6` (Opus 5.6) |
| `OPENAI_API_KEY` | your OpenAI key |
| `OPENAI_MODEL` | e.g. `gpt-6.3-astra` (GPT-6.3 Astra / Codex flagship) |
| `HF_TOKEN` | your Hugging Face token (optional) |
| `HF_MODEL` | e.g. a tool-calling model on HF Inference Providers (optional) |
| `JARVIS_AGENT_PROVIDERS` | order, default `anthropic,openai,huggingface` |

### Frontier presets (optional convenience, never a key or spending bypass)

`JARVIS_AGENT_PRESET` fills in a default explicit model + reasoning effort when
`*_MODEL` is unset; an explicit `ANTHROPIC_MODEL` / `OPENAI_MODEL` always wins.

| Preset | Default model | Reasoning effort | Default provider order |
| --- | --- | --- | --- |
| `astra` | `gpt-6.3-astra` (OpenAI GPT-6 Astra family) | `high` | `openai,anthropic,huggingface` |
| `codex` | `gpt-6.3-astra` (Codex flagship) | `xhigh` | `openai,anthropic,huggingface` |
| `opus` | `claude-opus-5-6` | provider adaptive | `anthropic,openai,huggingface` |
| `balanced` | `claude-sonnet-5-5` | provider adaptive | `anthropic,openai,huggingface` |

| Name | Default | Meaning |
| --- | --- | --- |
| `JARVIS_AGENT_REASONING_EFFORT` | preset effort or off | `low\|medium\|high\|xhigh\|max`, sent only to reasoning-family OpenAI-compatible models |
| `JARVIS_AGENT_PERSISTENT_MODE` | `false` | raises step budget 40 → 120 and enables checkpointed resumable goals (`jarvis_agent_runs`) |
| `JARVIS_AGENT_CRITIC` | `false` | optional second model pass that audits the draft reply against real tool results |
| `JARVIS_AGENT_TIMEOUT_MS` | `40000` (`90000` persistent) | per model turn timeout, clamped to 8–180 s |
| `JARVIS_AGENT_RUN_MAX_STEPS` | `120` | max checkpoint steps for a persistent run |
| `JARVIS_AGENT_RUN_TTL_HOURS` | `24` | expiry for an unfinished run |

Spending guard (remote calls are blocked until these are set):

| Name | Suggested |
| --- | --- |
| `JARVIS_REMOTE_LLM_ENABLED` | `true` |
| `JARVIS_REMOTE_REQUEST_LIMIT_DAY` / `_MONTH` | `100` / `1000` |
| `JARVIS_REMOTE_TOKEN_LIMIT_DAY` / `_MONTH` | `250000` / `2000000` |
| `JARVIS_REMOTE_USD_LIMIT_REQUEST` / `_DAY` / `_MONTH` | `1` / `5` / `50` |

Cost caps use the price table in `src/llm/models.mjs` (Astra 6.2/6.3 and Opus
5.6 are priced there); a model missing from it (including `arena-auto`) is
estimated conservatively at $20 input / $80 output per million tokens, so USD caps
can trip early until you add its real price there. Redeploy after changing variables.
Check: `GET /api/agent/harness/status` (returns configured providers + preset,
effort, persistent mode, critic flag; the app's Settings shows providers too).

## What v4.1 actually adds

- **Frontier fallback chain:** rate limits, outages, timeouts *and* unavailable
  model IDs (404 / `model_not_found`) fall through to the next configured
  provider; errors carry an `attempts` diagnostic list. Spending denials never
  fall through.
- **Deterministic self-verification:** every final reply is checked against
  successful tool results; unsupported "bhej diya / sent / called" claims get an
  honest caveat, and OTP/card-like secrets are redacted. Optional critic pass
  (`JARVIS_AGENT_CRITIC=true`) audits with the same spending guard and fails
  open to the deterministic check.
- **Self-repair:** failed tool calls return a repair hint (change approach, read
  screen/DOM first, use deep link or web), and a tool is disabled after 3
  consecutive failures so the agent cannot loop blindly.
- **Background browser computer-use (v4.2):** 19 human-like tools on hidden
  WebView tabs (up to 6) on the existing overlay root — HTTPS-only, shared
  cookies with the visible browser, navigate/wait/read_dom/click(by index,
  visible text or selector)/fill/press/select/check/hover/scroll/page_text/
  find/extract/back/forward/reload/tabs/show/hide. Password/OTP/PIN and file
  inputs are refused; send/pay/submit/delete asks Allow. CAPTCHA or login walls
  need `browser_show` and human completion. No visual OCR of hidden tabs —
  verification is text/DOM based, and nothing is claimed done until a read tool
  confirms it.
- **Persistent runs:** `GET|POST /api/agent/runs`,
  `GET /api/agent/runs/:id`, `POST /api/agent/runs/:id/step`,
  `POST /api/agent/runs/:id/pause` (device-authenticated). Phone chat commands:
  `agent goal: <goal>`, `goal resume karo`, `goals dikhao`, `goal pause karo`.
  Each `/step` is bounded by the 42 s server budget; progress is checkpointed so
  a run can resume later. Nothing runs invisibly in the background, and
  sensitive phone actions still require Allow.

### Local facts & Arena prompt caching

- **Deterministic local facts** (`src/harness/local-answers.mjs`, Android `LocalFacts.kt`):
  time, day/date, tomorrow and live weather (free Open-Meteo, no key) are answered
  with **0 Brain tokens / 0 LLM calls**; phone-side time/day never even hits the
  network. Compound requests are never hijacked. `JARVIS_LOCAL_FACTS=false`
  restores the LLM path. Local answers still get an ROI row with `usd: 0`.
- **Prompt-cache friendly prefix**: the system prompt carries **no per-turn
  timestamp** — the IST clock rides as a small leading user line instead, so
  `messages[0]` stays byte-identical across turns. Arena/OpenRouter-style
  gateways receive `cache_control: {type:"ephemeral"}` (default ON,
  `JARVIS_PROMPT_CACHE=false` to disable), with automatic retry without the
  field if a strict provider rejects it with 400/422. Anthropic-format calls
  keep their system/last-tool breakpoints. Real `cached_tokens` from Arena are
  accumulated in `/api/arena/usage` (`cacheReadTokens`, `cachedCalls`) and
  priced at the cache-read rate, never double-charged. Arena's `arena-auto`
  router hides the served model, so a cache hit depends on the contestant model
  and is not guaranteed; when it hits, the ~726-token context costs ~50–60
  uncached-token equivalents instead of full price.

### Data Packs (on-demand context + tools)

Default ON (`JARVIS_DATA_PACKS=false` restores the legacy 79-tool full-prompt mode).
Every prompt carries only a short persona/Marcus intro (~1 kB), the 19-pack id:topic
catalog, and one tiny `fetch_packs` tool — instead of the full charter + memories +
phone JSON + all 79 tool schemas (~41 kB, ~10,300 input tokens). Common intents are
pre-matched deterministically before the first model call (`deterministicPackHints`),
so simple prompts load just their small pack on turn 1 with no extra round trip.
Otherwise the model calls `fetch_packs` with exact catalog ids; the Brain resolves
those packs deterministically (0 Brain tokens, bounded to 2.4 kB each, max 6 loaded),
returns their data, and unlocks only their tool schemas for the next turn.
`state.loadedPacks` rides along in the phone's stateless `state` so follow-ups keep
the same loaded packs. Measured on a basic weather goal: **10,345 → 726 input tokens**
(14×), **$0.00316 → $0.00027**; generic first turn **373 tokens** (28×).

### Tier 1: outcome/ROI, evidence gate, 0-token wins, Arena balance guard

- **Outcome & ROI ledger** (`src/harness/roi.mjs`): every harness run records goal,
  tokens, estimated USD, successful tool calls, verified result and outcome tag
  (`kaam aaya / bacha / nahi` → `earned/saved/lead/client/content/shipped/none`).
  `GET /api/roi`, `GET /api/roi/digest`, `POST /api/roi/outcome`; Cloud Deck card
  `roi` shows “Aaj kharch ₹X → N kaam done, M leads, ₹Y attributed”, and the
  daily briefing includes the same deterministic line (0 Brain tokens).
- **Evidence-gated money actions** (`src/harness/verify.mjs`): claims of invoices,
  payment links, bookings, leads or published posts require a confirmed tool
  acknowledgement — pending handoffs, `waiting_user`, approval prompts and
  refused/failed tool results always produce an honest caveat instead.
- **Win → 0-token routine** (`LearningEngine` + `ExecutionEngine` on Android,
  `winRoutines` in Brain settings): a verified win with safe read/open/remember
  steps is saved deterministically and replayed on a matching goal with
  0 Brain tokens (`GET /api/routines`, `POST /api/routines/replay`, voice
  `win routine: <goal> | <step1>,<step2>`). Sending, paying, submitting and
  booking tools are never replayed.
- **Real Arena Usage / balance guard**: every Arena response's actual reported
  token usage is accumulated into the auto ($48) and direct ($15) buckets via
  `ARENA_AUTO_BUDGET_USD`, `ARENA_DIRECT_BUDGET_USD`, `ARENA_LOW_BALANCE_USD`
  (defaults 48 / 15 / 5). `GET /api/arena/usage` gives the daily spend digest and
  low-balance alert; the daily briefing repeats it; once estimated balance hits
  zero the harness hard-stops paid calls before contacting Arena. Arena does not
  publish a balance/billing REST API, so remaining balance is an accounting
  estimate — Billing on platform.arena.ai stays the source of truth.

### Honest limits

No code here trains or replaces a frontier model: raw reasoning quality is the
configured model's. Marcus's edge is orchestration (tools, verification,
repair, memory, checkpoints) plus real phone control. Live provider calls,
Arena DOM selectors, and physical-device behaviour are not verified in CI.
