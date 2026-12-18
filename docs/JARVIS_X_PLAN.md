# JARVIS X — From Voice Remote to Personal Agent
**Master plan · v1 · 18 Dec 2026 · branch `arena/b52022d0-jarvis`**

> **Thesis:** Aaj ka Jarvis ek *smart remote control* hai — tum bolte ho, ek deterministic
> parser + ek Flash call action queue karta hai. Jarvis X ek *persistent personal agent*
> hoga — wo phone ko perceive karega, tumhe yaad rakhega, Opus/Fable/Astra se reason karega,
> multi-step kaam khud plan karke karega, aur zarurat pade bina cheezon ko proactive rok
> dega. Muse jaisa, lekin tumhare phone ke andar, tumhare data ke saath, kisi bhi model ke saath.

---

## 1. Executive summary (pitch)

- **Aaj:** ~25 hardcoded actions, zero memory, zero reasoning depth, reactive only.
- **Jarvis X:** perception + memory + orchestration + skills + proactivity + voice, jisme
  har kaam ke liye sahi model route hota hai (Haiku → Opus → Fable → Astra).
- **Moat (Muse ke against):** on-device execution (accessibility/UI automation), tumhari
  memory tumhare control me, open connectors, per-task best-model routing — koi locked
  model nahi, koi ad-incentive nahi.
- **Cost:** heavy personal use par ~**$50–120/month**; aggressive cheap-model routing se
  ~**$25/month** tak. Simple commands par model call bhi nahi (deterministic raasta).
- **MVP:** Phase 0+1+2 = "Jarvis X Core" — memory + Opus/Fable orchestrator + validated
  execution. ~4–5 hafte. Yehi asli jump hai.

---

## 2. Reality check — Jarvis aaj kya hai (honest audit)

| Layer | Kya hai | Verdict |
|---|---|---|
| **Input** | Mic (system speech recognizer, one-shot), typed text, notification listener, quick-settings tile, assistant gesture | ✅ kaam karta hai, lekin turn-by-turn, koi conversation nahi |
| **Planner** | Deterministic regex parser (~25 action types) + optional Gemini Flash compound workflow | ⚠️ fast & safe, lekin rigid; novel request = "Execute intent" fallback |
| **Reasoning** | Nahi. Ek Flash JSON call, koi plan-act-verify loop nahi | ❌ yahi sabse bada gap hai |
| **Memory** | Nahi. Commands/tasks/rules persistent hain, lekin *tum* ke baare me kuch nahi | ❌ |
| **Perception** | Accessibility text nodes + notification text + telemetry (battery/wifi/volume) | ⚠️ text-only, koi screen understanding nahi |
| **Action** | DeviceActionExecutor (settings, apps, DND, brightness, media, alarm, SMS, call, UI tap/scroll) | ✅ solid, ~25 types |
| **Execution model** | Brain queue → phone heartbeat (3s) poll → execute → ack | ✅ reliable, lekin pull-only, no streaming |
| **Safety** | Sensitive approval, lock-screen block, claim-before-execute, device tokens | ✅ achha foundation |
| **Proactivity** | Fixed cron/interval/once + fixed if/then event rules | ⚠️ rules hi limits hain |
| **Connectors** | Internal vault labels only; WhatsApp send brittle UI automation | ❌ real integrations nahi |
| **Voice out** | Android TTS, monotone | ⚠️ persona nahi |
| **Observability** | Logs + dashboard | ⚠️ koi trace/eval/cost tracking nahi |
| **Testing/CI** | Node tests + Android unit tests + APK CI | ✅ |

**Bottom line:** Foundation *strong* hai (safety, permissions, bridge, Supabase). Missing woh 5
cheezein jo "assistant" ko "agent" banati hain: **memory, reasoning, perception, proactivity, skills.**

---

## 3. Target — Jarvis X ke 6 properties

1. **Perceive** — screen samjhe (vision/OCR), notifications classify kare, phone-state model banaye.
2. **Remember** — profile + episodic memory (pgvector), "remember/forget" commands, conflict resolution.
3. **Reason** — Opus/Fable orchestrator: plan → act → observe → verify → reflect; tool allowlist; self-correction.
4. **Act** — 25 built-in actions + skills + real connectors + UI automation with retry/verify; idempotent.
5. **Anticipate** — goals, habits, nudge engine, reasoning-based morning briefing; anti-spam budget.
6. **Personality & trust** — consistent voice, proactive cards, poora audit log, tumhare control me approval.

---

## 4. Architecture

```
┌──────────────────────────── YOUR PHONE (Android) ────────────────────────────┐
│  Voice           Screen            Notifications       Sensors     Apps        │
│   │               │                    │                 │          │        │
│  ┌▼──────────────────────────────────────────────────────────────────────┐   │
│  │ PERCEPTION      ScreenVision · NotifIQ · Telemetry · OCR · Contacts   │   │
│  └┬──────────────────────────────────────────────────────────────────────┘   │
│  ┌▼──────────────────────────────────────────────────────────────────────┐   │
│  │ ACTION          DeviceActionExecutor · UI Automator · Deep links · TTS │   │
│  └┬──────────────────────────────────────────────────────────────────────┘   │
│  ┌▼──────────────────────────────────────────────────────────────────────┐   │
│  │ BRIDGE          ForegroundService · heartbeat · offline queue · acks   │   │
│  └┬──────────────────────────────────────────────────────────────────────┘   │
└───────────────────────────────┬───────────────────────────────────────────────┘
                                │ HTTPS · device token · idempotency key
┌───────────────────────────────▼───────────────────────────────────────────────┐
│                      CLOUD BRAIN (Node / Vercel + Supabase)                    │
│  ┌──────────┐   ┌────────────────┐   ┌─────────────┐   ┌──────────────────┐   │
│  │ ROUTER   │→  │ ORCHESTRATOR   │→  │ TOOL LAYER  │→  │ EXECUTOR GATEWAY │   │
│  │ Haiku/   │   │ Opus / Fable   │   │ JSON schemas│   │ idempotent,      │   │
│  │ Muse Spark│   │ plan-act-verify│   │ + allowlist │   │ confirmed        │   │
│  └──────────┘   └───────┬────────┘   └─────────────┘   └──────────────────┘   │
│                         │                                                     │
│  ┌──────────────────────▼─────────────────────────────────────────────────┐   │
│  │ MEMORY   profile · episodic (pgvector) · goals · habits · sessions      │   │
│  └─────────────────────────────────────────────────────────────────────────┘   │
│  ┌────────────┐  ┌──────────────┐  ┌────────────────────────────────────┐     │
│  │ PROACTIVE  │  │ CONNECTORS   │  │ EVALS · COST · AUDIT · TRACES      │     │
│  │ goals/nudge│  │ Gmail, Cal,  │  │ golden sets · budgets · dashboards │     │
│  │ briefing   │  │ Spotify, WC  │  │                                    │     │
│  └────────────┘  └──────────────┘  └────────────────────────────────────┘     │
└───────────────────────────────────────────────────────────────────────────────┘
```

### Model routing (har kaam ke liye sahi engine)

| Kaam | Model | Kyun | List price (per MTok) |
|---|---|---|---|
| Intent route, extraction, classification, TTS prompts | Claude Haiku 5.5 / Muse Spark | fast, cheap, high volume | ~$0.10 / $0.50 |
| Roz ke orchestration, planning, memory writes, briefing | **Claude Opus 5.5** | best intelligence/price balance | $4 / $20 |
| Mushkil long-horizon goals, multi-app workflows, debugging | **Claude Fable 5.2** | 1M ctx, subagents, long runs | $8 / $40 |
| Vision/computer-use, bada context, web research, docs | **GPT-6 Astra** | computer use + 1.05M ctx + hosted tools | $10 / $50 |
| Known commands, routines, schedules, reminders | **Deterministic planner** (no model) | zero cost, zero latency, always safe | $0 |
| Provider down / quota hit | Deterministic fallback | kabhi bhi fail nahi hona chahiye | $0 |

> Model names env-config me rahenge (`JARVIS_LLM__*`). Jo bhi model available ho, uska ID
> daal do — architecture locked-in nahi hai.

---

## 5. Data model (Supabase additions)

```sql
create extension if not exists vector;

create table jarvis_profiles (           -- tumhare baare me structured facts
  id text primary key, subject text, predicate text, object text,
  confidence real default 1.0, source text, created_at timestamptz default now()
);

create table jarvis_memories (           -- episodic memory + embeddings
  id text primary key, kind text,              -- 'fact'|'event'|'preference'|'person'
  text text not null, salience real default 1.0,
  embedding vector(1536), source text, private boolean default false,
  created_at timestamptz default now()
);
create index jarvis_memories_embedding_idx on jarvis_memories
  using hnsw (embedding vector_cosine_ops);

create table jarvis_sessions (id text primary key, device_id text, title text,
  messages jsonb default '[]', created_at timestamptz default now());

create table jarvis_goals (id text primary key, title text, status text default 'active',
  plan jsonb, milestones jsonb, created_at timestamptz default now());

create table jarvis_nudges (id text primary key, goal_id text, text text,
  score real, status text default 'pending', delivered_at timestamptz);

create table jarvis_skills (id text primary key, name text, version text,
  manifest jsonb, risk text, enabled boolean default true);

create table jarvis_traces (id text primary key, session_id text, route text,
  model text, input_tokens int, output_tokens int, cost_usd numeric,
  latency_ms int, prompt_hash text, tool_calls jsonb, created_at timestamptz default now());

create table jarvis_oauth_tokens (provider text, scope text, token_enc text,
  expires_at timestamptz, primary key (provider, scope));   -- encrypted at rest
```

Purani tables (`jarvis_commands`, `jarvis_scheduled_tasks`, `jarvis_event_rules`,
`jarvis_notifications`, `jarvis_cloud_vault`, `jarvis_logs`) waisi hi rahenge — naye columns
add honge (`idempotency_key`, `trace_id`, `verified`).

---

## 6. Roadmap — 7 phases

### Phase 0 — Foundations: model layer, tracing, evals, cost guard · ~3–4 din
**Goal:** Ek provider-agnostic LLM layer + har call ka trace/cost. Bina iske agent nahi.
- `brain/src/llm/providers.mjs` — adapters: OpenAI-compatible, Anthropic, Google, Meta.
  Normalized `complete({model, messages, tools, responseFormat, maxTokens, temperature})`.
- `brain/src/llm/router.mjs` — route classify kare, model tier chune.
- `brain/src/llm/tracing.mjs`, `cost.mjs` — spans `jarvis_traces` me; daily budget cap;
  circuit breaker; deterministic fallback.
- `brain/test/llm.test.mjs` — mock fetch, assert routing + cost math + fallback.
- **Success:** golden set par router 90% sahi tier chunta hai; har call cost ke saath logged.
- **Files:** `brain/src/llm/*`, `supabase/schema.sql`, `brain/test/llm.test.mjs`.

### Phase 1 — Memory · ~1 hafta
**Goal:** "Yaad rakho" aur "bhool jao" — profile + episodic + retrieval.
- `brain/src/memory/{profile,episodic,retrieve,forget}.mjs`.
- Tools: `remember(text)`, `recall(query)`, `forget(id/query)`.
- Retrieval hybrid: pgvector cosine + keyword + recency; top-k orchestrator system prompt me inject.
- Memory write par dedupe + conflict resolution (purani value update hui ya nahi).
- `private` flag — sensitive memory LLM ko bheja hi na jaye.
- **Success:** 50-query suite par recall@5 ≥ 0.85; retrieval <150ms.
- **Files:** `brain/src/memory/*`, schema, `brain/test/memory.test.mjs`, dashboard memory tab.

### Phase 2 — Reasoning core (Jarvis X ka dil) · ~2 hafte
**Goal:** Opus/Fable orchestrator — plan → act → observe → verify → reflect.
- `brain/src/agent/loop.mjs` — max N steps; har step: tool call → deterministic validator →
  execute → verify (screen/notif/telemetry se confirm) → fail ho to replan.
- `brain/src/agent/tools.mjs` — har tool: JSON Schema + `risk` (`safe|sensitive|destructive`)
  + `requiresConfirm` + `idempotent` + `verify`.
- `brain/src/agent/confirm.mjs` — dashboard/phone par approval; timeout par cancel.
- `planCommand` ko upgrade: deterministic pehle (free/fast), ambiguous/compound par Opus/Fable;
  model ka plan validator se guzarna **mandatory** — model kabhi bhi arbitrary action nahi bhej sakta.
- `jarvis_sessions` se multi-turn context.
- **Success:** golden set (100 commands) par plan accuracy ≥90%; koi bhi unsafe action execute
  nahi hota bina confirmation ke; provider fail par deterministic fallback chalta hai.
- **Files:** `brain/src/agent/*`, `brain/src/planner.mjs` (extend), `brain/api/index.mjs`, tests.

### Phase 3 — Perception · ~2 hafte
**Goal:** Phone ki screen samajhna — vision + structured screen state.
- Android: `ScreenVision.kt` (screenshot via accessibility API 29+, downscale, cache/hash),
  `PerceptionService.kt` (screen-state publisher), `NotifIQ` (classify urgent/info/spam,
  entities: OTP/date/amount).
- Brain: `brain/src/perception/vision.mjs` — vision prompt →
  `ScreenState {app, activity, elements[{label, bounds, role}], text, confidence}`.
- UI automator ko raw coordinates ki jagah role/label-based targeting; retry + verify.
- **Success:** 20 real flows par UI automation success ≥80%; screen-state accuracy ≥85%;
  screenshot badalne par hi bheja jaye (bandwidth/cost bache).
- **Files:** `android/.../service/ScreenVision.kt`, `PerceptionService.kt`,
  `brain/src/perception/*`, schema `jarvis_traces` me vision usage.

### Phase 4 — Proactive agent · ~2 hafte
**Goal:** Tum command karo, Jarvis sochte rehta hai.
- `brain/src/proactive/{goals,nudges,briefing2,habits}.mjs`.
- Goals → milestones → tasks → nudges; nudge score = relevance × urgency × habit-signal.
- Anti-spam: max N nudges/day; dismissal se penalty (learning); "snooze/never" feedback.
- Briefing 2.0: Opus-generated — calendar, unread, tasks, weather, habits, 2 suggestions.
- **Success:** 5 demonstrated proactive behaviors; nudge spam shunya; briefing rating ≥4/5.
- **Files:** `brain/src/proactive/*`, `supabase/schema.sql`, dashboard cards, Android nudge UI.

### Phase 5 — Skills & connectors · ~2–3 hafte
**Goal:** Asli duniya se judaun — Gmail, Calendar, Spotify, Notion, Drive, WhatsApp, MCP.
- `brain/src/skills/registry.mjs` + MCP client; skill manifest (schema, scopes, risk).
- OAuth tokens encrypted (`jarvis_oauth_tokens`); per-connector read/write scope; disconnect.
- WhatsApp: notification quick-reply + (optional) Business API; fallback UI automation.
- **Success:** 6 connectors end-to-end; scope granularity; disconnect kaam karta hai.
- **Files:** `brain/src/skills/*`, `supabase/schema.sql`, dashboard connectors page.

### Phase 6 — Voice & experience · ~2 hafte
**Goal:** Muse jaisa conversational voice + chat experience.
- Wake word (on-device, low-power), streaming STT, streaming TTS, barge-in, interruptions.
- `VoiceConversationService.kt`; chat UI (`brain/public/chat`) with memory + artifacts.
- Persona config (name, voice, style) — tum ho, Jarvis nahi.
- **Success:** first-token TTS <800ms; multi-turn me context lose nahi hota.
- **Files:** `android/.../service/VoiceConversationService.kt`, `brain/public/*`, `brain/src/voice/*`.

### Phase 7 — Reliability, security, scale · ongoing
- Idempotency keys (provider + device), offline queue + sync, replay safety.
- Per-skill OAuth, sandbox (model output = data, kabhi code nahi), audit log, prompt-injection defense.
- Evals CI me (golden sets, regression), cost dashboards, retention controls.
- **Success:** 99.9% command delivery; zero key leakage; budget ke andar; har model action traceable.

---

## 7. Repo-by-repo changes

| Path | Change |
|---|---|
| `brain/src/llm/` | **NEW** — providers, router, tracing, cost |
| `brain/src/memory/` | **NEW** — profile, episodic, retrieve, forget |
| `brain/src/agent/` | **NEW** — loop, tools, confirm, planner upgrade |
| `brain/src/perception/` | **NEW** — vision, screen-state |
| `brain/src/proactive/` | **NEW** — goals, nudges, briefing2, habits |
| `brain/src/skills/` | **NEW** — registry, MCP, connectors |
| `brain/src/planner.mjs` | Extend — model path + validator + memory injection |
| `brain/api/index.mjs` | `/api/agent`, `/api/chat`, `/api/memory`, `/api/vision`, `/api/skills` |
| `brain/public/` | Chat UI, voice button, memory tab, nudge cards |
| `brain/test/` | `llm`, `memory`, `agent`, `perception` test suites |
| `android/.../service/` | `ScreenVision.kt`, `PerceptionService.kt`, `VoiceConversationService.kt` |
| `android/.../data/` | `JarvisLlmClient.kt` (on-device optional calls), secure token store |
| `android/.../personal/` | Memory view, goals view, proactive cards |
| `supabase/schema.sql` | 9 naye tables + indexes + pgvector |
| `README.md` | Naye capabilities + model config docs |

---

## 8. Model strategy & cost model (real list prices, Dec 2026)

**Assumptions (heavy personal use):**
- 200 agent turns/day; avg 3,000 input tokens (tools + memory + screen state), 700 output.
- 70% Haiku 5.5, 25% Opus 5.5, 4% Fable 5.2, 1% Astra.
- 50 screenshots/day; 10 min STT; 10k chars TTS.

**Monthly estimate:**

| Item | Calculation | Cost/month |
|---|---|---|
| Haiku (140 turns) | 0.42M in × $0.10 + 0.098M out × $0.50 | ~$0.09 |
| Opus (50 turns) | 0.15M in × $4 + 0.035M out × $20 | ~$13 |
| Fable (8 turns) | 0.024M in × $8 + 0.006M out × $40 | ~$1 |
| Astra (2 turns) | 0.006M in × $10 + 0.001M out × $50 | ~$0.6 |
| Vision (50 screens) | ~55k image tokens | ~$2 |
| STT + TTS | 10 min + 10k chars/day | ~$6 |
| **Total** | | **~$25–30/month** |

Power-user (saare turns Opus/Fable par, 500 turns/day): **~$100–150/month**.
> Prices change hoti hain — config me apni keys/prices daal kar budget caps lagayenge.
> Sabse bada lever: **routing** — 80% kaam deterministic + Haiku, sirf sach me mushkil
> kaam Opus/Fable/Astra.

---

## 9. Safety, privacy, guardrails (Muse ke Sentinel ke barabar + thoda aage)

1. **Deterministic validator hi execution ka gate hai** — model sirf propose karta hai;
   action allowlist + schema + bounds + confirmation. Model kabhi bhi arbitrary code/action nahi chala sakta.
2. **Sensitive/destructive actions** hamesha approval (dashboard/phone) — messages, calls, payments,
   deletes, sends. Timeout par cancel.
3. **Idempotency + replay safety** — crash ke baad dobara execute nahi (claim + idempotency key).
4. **Prompt-injection defense** — screen/notif content ko "data" maana jaye, instructions nahi;
   tool outputs par bhi schema validation.
5. **Privacy tiers** — `private` memories LLM tak nahi jati; screenshots ka hash-based dedupe;
   retention controls; "forget everything" command; keys sirf env/encrypted store me (APK/repo me kabhi nahi).
6. **Audit** — har model call, tool call, approval, execution `jarvis_traces`/`jarvis_logs` me.
7. **Cost circuit breaker** — daily/monthly cap; over-limit par deterministic mode.

---

## 10. Risks & mitigations

| Risk | Mitigation |
|---|---|
| Cloud ko screenshots/messages jaate hain | On-device redaction, `private` tier, retention controls, local-first option |
| Cost blow-up | Router + budget caps + batch API (50% off) + aggressive Haiku routing |
| Latency (model round-trips) | Deterministic pehle; streaming TTS; caching; on-device fast path |
| Android UI brittleness | Role/label-based automation, retry+verify, app deep links, fallback to notifications |
| Model hallucinated actions | Deterministic validator, allowlist, bounds, confirmation — model never executes directly |
| Provider outage/quota | Multi-provider fallback chain + deterministic mode |
| Lock-screen / OEM killing | Existing foreground service + battery-unrestricted + WorkManager (already present) |
| Scope creep | MVP pehle (Phase 0+1+2); baaki phases tab jab core proven ho |

---

## 11. MVP — "Jarvis X Core" (pehla build, ~4–5 hafte)

**Scope:** Phase 0 + 1 + 2. Yaani:
- Model layer (Haiku/Opus/Fable/Astra routing) + tracing + cost guard.
- Memory: profile + episodic + recall/forget + retrieval injection.
- Orchestrator: plan-act-verify-reflect + tool schemas + confirmation + deterministic fallback.

**Acceptance demo (yeh 5 cheezein chalun, toh Jarvis X Core real hai):**
1. `yaad rakho: meri meeting kal 3 baje hai` → memory me store; baad me `yaad hai kya?` → sahi recall.
2. `DND chalu karo, phir brightness 30% karo, phir Mom ko message bhejo ki late hun` →
   Opus plan → validator → execute → verify → ack.
3. Novel request jo aaj "Execute intent" ban jata hai → ab model plan karta hai, validated actions ke saath.
4. Provider band karo → deterministic fallback se kaam rukta nahi.
5. Har turn ka cost/token/latency trace me dikhe.

**Iske baad:** Phase 3 (perception) → Phase 4 (proactive) → Phase 5 (connectors) → Phase 6 (voice).

---

## 12. Demo script (jab poora ho jaye)

1. **Morning:** "Good morning Jarvis" → reasoning brief: aaj ki calendar, unread WhatsApp,
   dawa reminder, habit streak, 2 suggestions.
2. **Sick day:** "Jarvis, I have a fever" → doctor appointment draft, Mom ko message,
   DND on, reminder, lafz "aaj rest karne ka plan" memory me.
3. **Memory:** "remember meri sister ka birthday 12 Jan hai" → 9 Jan ko proactive nudge.
4. **Vision:** "screen padh ke summary do" → screenshot + vision → structured summary.
5. **Hard goal:** "UPSC ki taiyari is month se shuru karo" → Fable milestones + weekly tasks +
   approval → phir roz ka progress.
6. **Connector:** "Gmail me aaj ke important emails nikaalo aur calendar me slot bharo."

---

## 13. Worth-it pitch (final)

Aaj Jarvis tumhari *command* sunta hai. Jarvis X tumhari *zindagi* samjhega.
- **Remote → Resident:** wo tumhare phone me rehta hai, tumhe yaad rehta hai, tumhara kaam aage le jaata hai.
- **25 hardcoded actions → skills + connectors + UI automation** = practically unlimited tasks.
- **Ek locked model → per-task best model** (Opus/Fable/Astra/Haiku) = hamesha best intelligence, best price.
- **Tum control me:** memory, approvals, audit, retention — koi ad-incentive nahi, koi lock-in nahi.
- **Cost ~$25–150/month** — ek full-time personal assistant ki cost ke aage, ek agent jo kabhi sota nahi.

Muse ne dikha diya ki personal agent asli hai. Ab usse aage — **on-device execution + open models +
tumhari memory** — wahi moat hai jo Meta ki cloud-VM agent nahi de sakta.

---

## 14. Status — base built (is branch par)

**Ho gaya (model-agnostic, keys ke bina bhi chalta hai):**
- **Phase 0:** `brain/src/llm/` — providers (Anthropic/OpenAI/Google/Meta), router, tracing,
  cost math, budget guard, retry, deterministic fallback. `jarvis_traces` table.
- **Phase 1:** `brain/src/memory/` — remember/recall/forget + context builder, dedupe,
  profiles. `jarvis_memories`, `jarvis_profiles`.
- **Phase 2:** `brain/src/agent/` — 30+ tool schemas, deterministic validator, model planner
  (memory + phone state inject), hybrid fast-path, approval gate, **verify** step
  (`brain/src/agent/verify.mjs` — execute ke baad telemetry se asar confirm hota hai),
  `/api/agent`.
- **Phase 4 (base):** `brain/src/proactive/` — goals + milestones, nudge budget/delivery,
  briefing 2.0. `/api/goals`, `/api/proactive/tick`, `/api/briefing`.
- **Phase 3 (base):** `brain/src/perception/` — screenshot → structured screen state + summary.
  `/api/perception/describe`. (Android capture hook agla step.)
- **Phase 5 (base):** `brain/src/skills/` — manifests + SSRF-guarded webhook executor.
  `/api/skills`, `/api/skills/run`. (OAuth connectors agla step.)
- **Chat:** `brain/src/chat/` — multi-turn sessions + memory context. `/api/chat/session`.
- **PR #13 merge:** `ProviderRouter` + 5 providers, `MemoryEngine` (pgvector), `ContextBuilder`,
  `AgentLoop`, `ToolRegistry`, `SafetyGuard` — sab coexist karte hain, route collision
  `/api/chat` → `/api/chat/session` se solve.
- **Dashboard:** nav → **Jarvis X** page (chat, memory, model/budget, traces, goals, skills).
- **Schema:** `supabase/schema.sql` me 7 naye tables + settings columns.
- **Tests:** `brain/test/{llm,memory,agent,verify,jarvisx}.test.mjs` — 54/54 pass
  (verify: plan → validate → execute → verify → ack + provider-outage fallback).
- **APK:** `android/` v2.1.0 (versionCode 4) — Brain ka plan + verification ab phone
  par dikhta hai (ack message + Ask Jarvis notification). Release `latest` par signed APK,
  versioned asset `jarvis-agent-2.1.0.apk` aur `jarvis-agent.apk.sha256`.
- **Live:** `https://marcuss.vercel.app` — `/api/health` se `version: 1.1.0`,
  `jarvisX: true` confirm hota hai.

**Agla qadam (jab keys confirm hon):** asli model calls + Supabase pgvector embeddings,
Android screenshot/voice hooks, aur OAuth connectors (§6 ke Phase 3/5/6).

Model config env me (`JARVIS_LLM_*`, dekho `.env.example`); repo/APK me kabhi key nahi.
