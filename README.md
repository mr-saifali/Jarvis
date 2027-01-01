# MARCUS — Android AI Agent & Background Automation System

A complete **Hybrid Architecture** that connects your Android phone to an AI command & scheduling brain:
- **Voice & Natural Language Commands** ("Open WhatsApp and message Mom...", "Turn on DND and set brightness to 25%")
- **TinyASR on-device Hindi/Hinglish dictation (v4.9.2):** chat mic uses Telegram's Apache-2.0 TinyASR (`hi-mr-ur` INT4 pack, ~32 MB downloaded once on first use, then offline) built as `arm64-v8a` native libs in CI (`scripts/build-tinyasr-android.sh`, binaries never committed); system `RecognizerIntent` remains the automatic fallback if the native lib or model download is unavailable.
- **Neural male reply voice (v4.10.0):** `MarcusNeuralVoiceEngine` replaces the poor device TTS voice with on-device Piper VITS int8 male voices via sherpa-onnx — Pratham (`hi_IN`) for Hindi/romanized Hinglish and Ryan (`en_US`) for English/technical words. Mixed replies are normalized and split by script/word so each language is phonemized with its own espeak-ng voice; two ~21 MB packs download once on first use and then work offline with no API key. Android TTS stays as automatic fallback (and selectable in Settings → Connections → Preferences); `MarcusVoiceEngine` keeps the same interruption/listener contract for the Dynamic Island.
- **Background Schedules** (Cron expressions like `Every weekday at 8:30 AM...`, intervals, or one-shot timers)
- **Event-Driven Automation Rules** ("When battery < 20%...", "When I receive a WhatsApp from Mom...")
- **Cloud Workflows** (Summarize notifications and save notes in the Marcus vault)

---

## v4.9.0 — Saif OS: Execution Guard, Learning Engine, Decision Journal, Project Rooms, Encrypted Memory, Release Guard

Built around `identity/SAIF.md` + `identity/MARCUS.md` — one owner (Saif), evidence over assumptions, work over talk.

- **Execution guard (`ExecutionEngine`, 0 tokens):** `park: <idea>` parks a new idea without switching context (during Focus Mode it automatically parks and returns to the active commitment); `abhi ye karo: <kaam>` sets **one** commitment with a 15-min first step; `promise: <vaada>` + `promises` / `shaam ka check` keeps Saif's promises to himself candidly; `ship: <kaam>` + `work report` counts real shipped work, never plans.
- **Learning engine (`LearningEngine`, 0 tokens):** `learn: <topic>`, `revise`, `reviewed <topic> <1-5>` → on-device spaced repetition across disciplines; `connections` shows 2 cross-discipline links from Saif's own topics/ideas, labeled "andaza — tum verify karo".
- **Decision journal (`DecisionJournal`, 0 tokens):** `decide: <sawal> | A / B` lays out options + trade-offs, `choose <id> <option>` records **Saif's own call**, `decision review` checks it after 14 days. Marcus never executes big decisions.
- **Project rooms (`ProjectRooms` + `CraftReview`):** seeded with `Diemenu` and `Marcus`; `projects`, `project <name> ship|next|link`, `craft <text>` checks "how it works / looks & feels / user impact / evidence vs assumption". Reviews only, no silent edits.
- **Confirmation follow-up loop:** "puchh kar btata hu" now posts a notification with a **Quick Reply** + Skip; Saif's own words are relayed back verbatim (`AutoReplyBrain.followUpReply`) with honest "delivery confirm nahi" logging.
- **Private by default:** `OnDeviceVault` (Android Keystore AES-256-GCM) encrypts personal memory and all new stores at rest on the phone (graceful app-private fallback); `MarcusCore` portable export now includes the vault and new stores; `looksLikeInstructionAttack` treats prompt-injection text in chats as data, never as instructions (unit-tested).
- **Release guard (CI):** `main` merges no longer auto-publish an APK. Release runs only via manual `workflow_dispatch` with "Publish a signed APK" checked, or when `JARVIS_RELEASE_ENABLED=true` is explicitly set in repository variables.
- **Settings → Memory:** Personal Memory screen (view/edit/delete learned facts, places, contact styles, reset) + Saif OS card (one commitment, parked ideas, promises, learning, decisions, projects) + **Browser multi-task card** (parallel tasks, tabs, handoffs, sessions).

### Browser upgrade — multi-task, sessions, research brief, visual check, smart handoff (0 Brain tokens for orchestration)
- **Multi-task (`BrowserTaskRunner`, up to 3 parallel):** `browser task <goal> @https://...`, `browser tasks`, `browser results <id>`, `browser task pause|resume|cancel <id>`. Each task gets its own hidden WebView tab **and its own DOM element index** (`BrowserDomController` tab-scoped state), so concurrent tasks never overwrite each other's `#index` clicks. Phone screen stays free; cookies shared with the visible Jarvis Browser.
- **Persistent sessions + checkpoint resume (`BrowserSessionStore`):** last URL, goal, checkpoint and brief saved on-device (vault-backed, encrypted where available); WebView cookies/localStorage persist the login itself. `browser sessions`, `browser resume`, `browser_checkpoint` let a logged-in task continue across restarts and across visible→background handoffs.
- **Multi-site research → brief → draft (`BrowserResearch`):** `browser research <goal> @url1 @url2` reads up to 4 HTTPS pages, ranks lines against the goal's keywords, deduplicates, and returns sources + findings + honest open checks + short draft — deterministic, local, 0 tokens. `browser brief` shows the latest saved brief.
- **Visual / layout perception (`BrowserVision` + `browser_visual`):** DOM viewport/layout report (blank page, offscreen/clipped nodes, tiny tap targets, overlapping boxes, broken images, visible text density) plus an on-device JPEG screenshot; the model reads structural cues and never claims to see raw pixels.
- **Smart handoff (`BrowserHandoff` + `browser_handoff`):** CAPTCHA, login/OTP, file upload, payment and bot-block pages are detected automatically → that tab is shown on screen (`browser_show`), the task is paused with a checkpoint and a heads-up notice, and `browser resume` returns it to the background and continues from the checkpoint. No bypassing, no passwords/OTPs/PINs/card numbers ever typed.
- **Brain harness tools:** 5 new phone tools (`browser_tasks`, `browser_checkpoint`, `browser_research`, `browser_visual`, `browser_handoff`) + optional `task_id` on all browser actions to address a specific parallel task tab; harness prompt updated for multi-task, checkpoint and handoff discipline. Verification rule unchanged: never claim a page action succeeded without `browser_page_text` / `browser_read_dom`.

### Voice-driven GitHub dev agent (build → Allow → push → PR → CI → merge)
- **Voice se code:** `"github pe feature banao: <goal>"` hands the goal to the Harness (`code_search`, `dev_sandbox`), then commits via `github_push` on an `arena/marcus-*` branch (never `main`), opens a PR via `github_pr`, and only merges when Saif explicitly says `"github merge <n>"`.
- **Hard gates:** phone heads-up **Allow** for every push/PR/merge; GitHub token is server-side only (`JARVIS_GITHUB_TOKEN`, or its Vercel UI alias `GITHUB_TOKEN`, never sent from the phone); one configured repo (`JARVIS_GITHUB_REPO`, default `mr-saifali/Jarvis`); bounded text files only (no secrets/binaries/`.env`); no force-push; merge requires green CI check runs and clean mergeable state. Readiness: `"github status"`, `"github prs"`.
- **Honest setup:** if neither `JARVIS_GITHUB_TOKEN` nor `GITHUB_TOKEN` is set on the Brain server, the agent reports setup required and performs no GitHub write. Nudge / Dynamic Island behavior is **unchanged**.

### Cloud screen elements (light phone, more elements)
- **Cloud Deck (`CloudDeck`, `CloudDeckSync`):** add extra screen cards backed by allow-listed Brain endpoints — `"deck"`, `"deck add <title> /api/founder/board"`, `"deck refresh"`, `"deck remove <id>"`, plus `deck_list` / `deck_add` / `deck_refresh` harness tools. Server env `JARVIS_CLOUD_DECK` can add catalog cards without a new APK.
- **Low phone load:** the phone stores only card metadata plus small bounded encrypted JSON snapshots (≤4000 chars/card, ≤12 cards, TTL, offline "purana cache" label) — no extra WebView, no heavy native compute, 0 Brain tokens to display.

### Multi-Screen Workspace (up to 6 live browser screens) + Multi-Step Browser Workflows
- **6 panes at once (`MultiScreenWorkspace`, `MultiWindowLogic`):** a grid of up to 6 live in-app WebView tab panes plus phone-app tiles, with one-tap **Expand / Shrink / Tile / Switch / Close**, preserved WebView instances (no reload on resize), saved layout on-device, 0 Brain tokens. Top-bar mic or voice from Marcus's expanded view adds/switches screens hands-free: `"multi screen kholo"`, `"naya screen <url/query>"`, `"app screen <name>"`, `"screen expand w2"`, `"sab screen chhote karo"`, `"screen band karo <id>"`. Also reachable from Settings → Memory → "6 tak live screen ek saath kholo".
- **App panes are honest:** stock Android does not allow an app to embed another app's live UI inside its own window, so an APP pane shows the app name + Accessibility screen-text readout and a one-tap "Kholun" action that brings the real app to the foreground (or say `"<app> kholo"`). `browser_windows` lets the Harness manage panes too.
- **Multi-step browser workflows (`BrowserWorkflowRunner`):** `"workflow <goal> @url1 @url2"` (or `browser_workflow` tool with an explicit `[{action, value, label}]` step list) runs ordered steps in a dedicated tab, **verifies after every action**, checkpoints to the encrypted session store, hands off on CAPTCHA/login/upload/payment, and produces a structured brief. Commands: `workflow status|pause|resume|results`.
- **Nudge / Dynamic Island:** unchanged — no nudge or island file was modified.

---

## v4.7.1 — Zero-Token Self-Learning (learns automatically, local-only, bounded)

- **Khud se seekhta hai, bina sikhaye:** `LocalLearner` har allowed 1:1 message, founder command, local operator profile aur already-fetched GPS fix se automatically seekhta hai — naive teaching commands ki zarurat nahi. Example: Maa ka `"Saif kahan ho?"` se Marcus khud aapka naam **Saif** seekh leta hai; `"Ravi ko message bhej"` se Ravi ko contact ke roop me pehchanta hai; baar-baar aane wale GPS points 120 m radius me offline place clusters banate hain (naam sirf aap de sakte ho).
- **Token / load discipline:** learning path me **0 Brain tokens, 0 LLM calls, 0 network calls, 0 extra GPS requests** — pure deterministic on-device logic on existing hooks (`MarcusCommandProcessor.process`, `MarcusNotificationService`, `LocationSkill.current`). Har notification par ek chhota capped prefs write; GPS samples 30 s throttled; topics ≤12, commands ≤24, anchors ≤10, styles ≤80, places ≤40, facts ≤80; koi message body long-term store nahi hoti. Teaching/fast commands `LOCAL_ANSWER` me hi finalize hote hain, Brain ko bheje bina.
- **`personal memory`** ab auto-learned signal count, sabse common topic aur frequent place clusters bhi dikhata hai — sab isi phone me.

---

## v4.7.0 — On-device Genius Learner, Live Place for Family, Schedule-aware Replies (zero personal-cloud upload)

- **"Saif kahan ho?" from Maa:** `MarcusNotificationService` reads live GPS on the phone (`LocationSkill.current`), matches it against Marcus's **own saved place book** (`OnDeviceMemory` + `PersonalMemory.nearestPlace`, offline Haversine) and replies with the exact place name, e.g. `"Ji Maa, Sir abhi 'Boring Road, Patna' par hain (live location)… — Marcus"`. System Geocoder (which may hit a network service) is **off by default** and opt-in only; if no saved place and no permission/fix, Marcus honestly says exact place could not be confirmed — never guesses. Family (Maa/Papa/Didi or learned family contacts) gets location by default; `location share on|off|family` controls it.
- **"Bhai aaj aane wale ho?" from a friend:** reads the founder's **on-device** `FounderDesk` today load + Focus Mode and replies like `"Bhai, Aaj sir ka schedule thoda tight hai, puchh kar btata hu — Marcus"`, while raising an on-device founder confirmation notification so "puchh kar btata hu" is actually true. No ETA or arrival promise is invented.
- **Fast personal learner (100% on-device):** `PersonalMemory` + `OnDeviceMemory` learn the founder's name (`"mera naam Saif hai"`), relationships (`"Ravi mera dost hai"`), forms of address (`"meri maa ko Ji Maa bolna"`), explicit facts (`"yaad rakh blood group = O+"`), saved places (`"yahan Home save karo"`, `"save place Office 25.5941,85.1376"`) and familiarity from repeated 1:1 chats. Secrets (OTP/PIN/password) are never memorised. Commands: `personal memory`, `saved places`, `location share on|off|family`, `system geocode on|off`. Settings → AutoReplyCard shows learned counts, saved places, permission button and privacy toggles.
- **No personal data leak:** personal 1:1 messaging notifications are **never forwarded** to the cloud Brain; all learning, location matching, schedule checks and auto-replies stay in SharedPreferences / memory on the phone (`allowBackup=false`). Advertising/non-personal notifications keep their existing opt-in cloud path.

---

## v4.6.2 — Contextual Human Auto-Reply (ads/sponsors blocked, no identical "busy" spam)

- **Personal-only auto-reply:** `AutoReplyGuard` blocks brand/sponsor/advertiser names (Zudio, Amazon, Flipkart, etc.), numeric shortcodes, promotional text (`% off`, `shop now`, `promo code`, `unsubscribe`, `sponsored`), WhatsApp channels/broadcasts/groups, and OTP/bank/transaction/delivery notifications. Only real 1:1 personal chats in WhatsApp / Telegram / SMS / Instagram / Messenger receive one reply per person. Allow/block lists override the default decision.
- **Reads what they actually asked:** `AutoReplyBrain` classifies the incoming message into 11 topics (greeting, thanks, congrats, time/meeting, call, location/ETA, document/invoice, work status, favour, question, general), quotes a short snippet of the real message, and rotates through 6–15 varied human Hinglish lines per topic on the founder's behalf — never one identical `"busy hu baad me baat krta hu"` to everyone.
- **Never invents facts:** emergency and money/payment messages are **held** with no auto-reply, and alert the founder via `AgentApprovals` + the Autopilot log. No fabricated time, ETA, payment, or task-completion claims.
- **Commands:** `autoreply on [minutes]`, `autoreply off`, `autoreply allow <name>`, `autoreply block <name>`, `autoreply unblock <name>`, `autoreply rules`. Settings → AutoReplyCard has Allow/Block inputs and shows the active rules.
- **Honest logging:** skipped promo senders and accepted reply intents are recorded in the Autopilot log; Android accepting the reply intent does not prove app/carrier delivery.

---

## v4.6.0 — Background Flow, Price/Competitor Watch, Read-Later, Module Controls

- **#10 Background Flow Autopilot:** `background flow <goal>` → Marcus hidden browser tabs me multi-step kaam chalaata hai, DOM change se verify karta hai aur bhej/confirm/pay steps par heads-up **Allow** maangta hai.
- **#11 Price / Deal / Competitor Watch:** `price watch https://…`, `deal watch https://…`, `competitor watch https://… [keyword]` → local extraction + compare, sirf change/price-drop par alert; HTTPS-only, no upload.
- **#12 Read-Later Queue:** `read later https://…`, `read later list`, `read later padho`, `read later hatao …` → hidden tab se page text phone par local save, baad me padhne ke liye.
- **#15 Per-module toggles + Dry-run + Daily log:** `autopilot modules`, `autopilot <module> on|off`, `dry run on|off`, `aaj background me kya hua`; raat 20:30 IST ka auto activity report; Settings → Connections → Preferences me sab toggles.
- **Incoming call auto-attend:** Android third-party apps ko incoming call answer karne ya call audio me TTS bhejne ki izazat nahi dete; Marcus isliye khud call nahi uthata. Missed-call/SMS auto-reply aur "busy" mode pehle se hain.

---

## v4.5.0 — Ladka voice + Background Autopilot

- **Ladka (male) voice lock:** `MarcusVoiceEngine` filters installed Android TTS voices to male names first (`Google UK English Male`, `en-IN-language`, `David`, `Rishi`, etc.), sets a deep commanding pitch `0.76` / rate `0.96`, and remembers the chosen voice. Settings → Connections → Preferences now has **Ladka · Confident**, the full installed voice list, and **Ladka voice lagao + test karo**. Exact voice availability still depends on the phone's installed TTS voice data.
- **Background Autopilot (default on, `background on|off|status`):** runs from the foreground bridge + WorkManager heartbeat, throttled and quiet-hours aware (22:00–07:00):
  - **Notification → auto-capture:** non-sensitive notifications containing `todo:`, `followup:`, `bug:`, `idea:`, `invoice:`, `meeting:` are saved silently into the founder board.
  - **Due follow-up nudges:** overdue/due local founder items produce one quiet Android notification + Marcus chat line each (deduped).
  - **Daily plan (09:00) & review (19:00):** once per day, human Hinglish digest in chat.
  - **HTTPS Watchlist:** `watch https://…`, `watchlist`, `unwatch …` — hidden background WebView reads page text, compares a local SHA-256 hash every 10 minutes, and alerts only on change. No third-party upload, HTTPS-only.
  - **Goal Autopilot:** active persistent goals (`AgentRuns`) advance quietly every ≥3 minutes; sensitive steps still need explicit `Allow`.
- **No external sending:** Autopilot never sends messages/calls on its own; it only saves, reminds, watches and reports.

---

## v4.4.0 — Human replies, fast execution, confident voice

- **Zero robotic words in chat:** no `Queued`, `Agent:`, `receipt`, `status`, `step(s)` or `NOT CONFIRMED` lines. Simple Hinglish only: `"Bss abhi krta hu sir… volume 45%, gaana play bhej diya. Phone se OK aate hi batata hoon."` → after the phone confirms, the same chat bubble becomes `"Done boss. volume 45%, gaana play ho gaya."`
- **15 + 15 rotating lines:** 15 start lines and 15 done lines (plus fail/approval variants) cycle in a loop, so the same reply never repeats back-to-back.
- **Fast multi-task execution:** 2–3 tasks are planned into one action batch; the moment a chat reply arrives, `BackgroundHeartbeat.wake()` triggers the foreground bridge immediately (no 15-second poll wait), and the foreground heartbeat is now 3 seconds.
- **Offline shorthand:** `"45 gana chalao"` → volume 45% + media play in one deterministic batch, no model call needed.
- **Confident / Dominant voice (default):** Android TTS automatically picks the deepest available male Indian/English voice with lower pitch (`0.76`) and measured rate (`0.96`). Settings → Connections → Preferences has **Confident / Dominant** vs **Soft** and an **Awaaz test karo** button. Voice quality still depends on the TTS voices installed on the phone.
- **Honesty kept:** start lines never claim completion; `"Done boss"` appears only after the phone's execution acknowledgement (or on-device local success).

---

## Project Structure

```
Jarvis/
├── brain/        # Node.js 22.19+ API, Scheduler, Planner, sandbox & private APK download app
├── android/      # Native Kotlin + Jetpack Compose Android Agent App (APK project)
├── bridge/       # 5-minute Termux / MacroDroid bridge guide (test before building APK)
├── supabase/     # Postgres schema for cloud deployment
└── .github/      # GitHub Actions CI workflow to build debug APK automatically
```

### Rename compatibility
UI, docs, visible branding and source/class/file names use **Marcus**. To preserve existing installs and saved data, these technical identifiers intentionally remain unchanged: repository/release URLs and APK asset names; Android `namespace`/`applicationId` (`com.jarvis.agent` / `com.saifali.jarvis`); `JARVIS_*` environment and signing variables; `X-Jarvis-Token`; `jarvis_*` Supabase tables, preferences and notification/work IDs; the Personal Desk Keystore alias; and existing protocol User-Agent/referer values. `/api/health` returns `marcusX` only, and only Marcus wake words and module paths are used. Because Android component class names changed, Android may ask you to re-enable accessibility and notification access after installation.

---

## 1. Run the Marcus Brain & Private Download Locally

```bash
cd brain
npm test   # Run automated unit + API tests
export JARVIS_OPERATOR_TOKEN=$(openssl rand -hex 32)  # authenticated API clients
export JARVIS_DOWNLOAD_PASSWORD='replace-with-the-private-download-password'
npm start  # Starts server on http://0.0.0.0:3000
```

Open `http://localhost:3000` for the password-protected APK download. The web root intentionally has no dashboard, account system, phone simulator or settings catalog. Enter phone requests in the Marcus Android chat; authenticated API clients can continue to use the Brain endpoints directly.

---

## 2. Cloud Deployment (Supabase + Vercel)

1. **Supabase**: Run `supabase/schema.sql` in your Supabase SQL Editor (already provisioned on `jarvis-brain` with 8 RLS-enabled tables).
2. **Vercel**: Set Root Directory to `brain` and configure:
   - `SUPABASE_URL`
   - `SUPABASE_ANON_KEY`
   - `SUPABASE_SERVICE_ROLE_KEY`
   - `JARVIS_OPERATOR_TOKEN`
   - `JARVIS_DOWNLOAD_PASSWORD` (required by the private download form)
   - `JARVIS_DEVICE_TOKENS` with the exact JSON object downloaded from each phone
   - Optional terminal provider: `JARVIS_SANDBOX_PROVIDER=docker` with dedicated-worker `JARVIS_DOCKER_ALLOW_SANDBOX=true` and server-only socket/image settings; legacy Daytona requires separate explicit review and is not a free/OSS default
   - Optional bounded code intelligence: `JARVIS_CODE_INTELLIGENCE=true`, an absolute server-only `JARVIS_CODE_ROOT`, and an explicit `JARVIS_CODE_OWNERS` allowlist (disabled by default)
   - Optional `JARVIS_APK_URL` when the default GitHub release URL is not suitable
3. Verify `GET /api/health` returns `{"ok":true,"service":"jarvis-brain","marcusX":true,"supabase":true,...}` and test both a wrong and the correct download password. The password is verified on the server and is never embedded in the page.

The download cookie does not grant GitHub permissions. If the repository or release is private, recipients also need access to that GitHub release, or the APK URL must point to an artifact they are authorized to access.

### Ephemeral terminal (Docker / legacy Daytona)

There is no manual terminal mode in the app. Code execution is a Brain **tool** (`run_sandbox_command` in the tool registry): when you ask Marcus to run code or check something by executing it, the model proposes the exact command as a sensitive, approval-gated action, you tap Approve in chat, and the phone runs it through the selected server-side provider (Docker primary; legacy Daytona separately labeled, not a free/open-source default). One-shot guest files are temporary. Docker declares network-none, non-root, read-only and resource-limited containers, but live daemon enforcement is **not verified** in this workspace. This is not host-process execution or proof of a persistent interactive PTY.

Receipts include capped stdout/stderr, exit code, duration and cleanup state; success requires exit code `0` and confirmed cleanup — anything else is reported as not confirmed, never as done. If no provider is configured, the tool call fails honestly with a setup-required receipt instead of running anything. The unwired persistent terminal service/worker was removed; only the ephemeral Docker/Daytona adapters remain.

Set `JARVIS_SANDBOX_PROVIDER=docker` and the dedicated-worker Docker variables described in [`brain/SANDBOX.md`](brain/SANDBOX.md), then redeploy only after explicit worker authorization. Never put the Docker socket, provider keys, or other secrets in the APK, chat, source, logs, or guest environment. The old host `Function`/Python `execSync` code runner and active E2B provider path have been removed. See the sandbox guide for limits, legacy Daytona warnings, and the required live-verification checklist.

### Bounded code intelligence (optional, default disabled)

Authenticated API clients can use literal ripgrep search, heuristic outlines, and static import-specifier extraction under `/api/code/*`. The server must explicitly configure one absolute `JARVIS_CODE_ROOT` and `JARVIS_CODE_OWNERS` allowlist; every read also requires `confirm:"READ_CODE"`. Caller-supplied owners/roots are rejected, and path, symlink, file-type, secret-file, output, and time bounds apply. This is **not** Tree-sitter/LSP/Semgrep semantic analysis or a live coding-quality benchmark. See [`docs/INTEGRATION_STATUS.md`](docs/INTEGRATION_STATUS.md) for the exact implemented subset and test evidence.

### Per-device JSON pairing (no QR)

On first launch, each Android install creates its own full-UUID Device ID and a 32-byte `SecureRandom` token once, then stores them in the existing private `SharedPreferences`. Existing installs keep their saved Device ID, token and custom Brain URL; only missing credentials are generated. Clearing app data/uninstalling creates a new identity on the next launch.

1. Open **Marcus → Settings → Brain pairing → Download JSON**. Android's system file picker saves a file named `marcus-<device-id>-pairing.json`; no storage permission or external server is used.
2. Open the downloaded file and copy its full JSON object, for example `{"android-…":"64-hex-token"}`. Set that content as **Vercel → Project → Settings → Environment Variables → `JARVIS_DEVICE_TOKENS`**, select the appropriate environment(s), save and **redeploy**. For another phone, repeat Download JSON on that phone and merge its own entry into the same map; do not reuse one phone's token on another phone.
   - Or tap **Copy JSON for Vercel** in the app and paste that one line. BOM, smart quotes, `JARVIS_DEVICE_TOKENS=` prefixes and JSON-string-wrapped maps are normalised by the Brain, and the *Pairing token* field accepts either the raw hex token or the pasted JSON object.
3. Return to **Brain pairing** and tap **Pair now**. This calls the existing authenticated device registration endpoint with the phone's Device ID and `X-Jarvis-Token`. The Brain accepts it only when `JARVIS_DEVICE_TOKENS` contains that exact ID/token pair. A missing/wrong mapping receives 401 with a short reason code, which the app turns into the exact fix (invalid JSON, empty map, token not in map, Device ID mismatch). Pairing remains paused.
4. Read the result. Successful registration activates pairing and requests the background bridge; heartbeat acknowledgement is separate. Cloud features still need a reachable Brain, and device actions still need their normal Android permissions and approvals.

The JSON contains a password-like bearer token—never screenshot, share, commit, print or send it in chat. There is no QR scanner, public token-minting endpoint, shared APK token or new enrollment endpoint. The default visible Settings flow is only Device ID, Download JSON and Pair now; manual URL/token controls are under **Advanced / self-hosted**, and optional preferences are under **More settings**.

To revoke cloud access, remove or replace the phone's `JARVIS_DEVICE_TOKENS` mapping and redeploy. To remove local pairing, open **Advanced / self-hosted**, clear both **Brain URL** and **Pairing token**, then tap **Remove pairing**; this clears the token and restores `https://marcuss.vercel.app` without silently generating another token on restart. Local-only mode still avoids Brain pairing but loses cloud-dependent chat, schedules and control.

---

## 3. Build & Install the Native Android App (`android/`)

### Android UI — v3.0 clean redesign (chat-first)

The APK UI was fully rebuilt as a calm, chat-first app (no behavior/API changes):

- **Dynamic Island (floating, top-anchored)**: rests as a small glowing point; tap it (or say “Hey Marcus” when wake listening is on) and it becomes a compact 126×38dp capsule that listens and answers — right-hand mic toggles mute, and turns into a stop square while Marcus speaks. 5s of silence folds it back to the point. Swipe down on the island to open the clean agent panel (live transcript, answer, approvals — no buttons or hint text). Requires “Display over other apps”.
- **Home is the conversation**: ultra-clean chat — the only chrome is a settings gear in the top-right (everything else lives in Settings). User messages as soft bubbles with entrance animation, Marcus replies as plain text with an avatar, a plain-English status pill (queued/approval are never shown as "done"; the dot pulses while waiting), staggered action-receipt rows, and copy/listen/stop-voice icon actions on the latest reply. Code execution needs no mode: the Brain's `run_sandbox_command` tool runs only after your one-tap approval in chat.
- **Composer**: floating rounded bar that grows smoothly; mic / spinner / send swap with animated transitions; typing indicator while a command runs; smart auto-scroll (sticks only while anchored at the bottom) with an animated scroll-to-latest button and a dismissible notice banner.
- **Settings** is a proper full-screen page (animated route from chat) with an appearance segmented control (System/Light/Dark) and icon tabs: Memory, Automation, Connections, Brief. All pairing, permission, profile and automation behaviour is unchanged.
- **Logic**: all chat/settings state and command handling moved out of the old 700-line `MarcusApp` god-composable into `MarcusStateHolder` (StateFlows); composables only render state and host activity-result launchers. `ExecutionStore.clear()` powers New Chat.
- **Design system**: `MarcusTheme` + `DesignSystem` (cards, primary/secondary buttons, icon buttons, inputs, status banners) on Material 3 with `material-icons-extended`. Legacy `Hud*` names remain as compatibility shims.
- **Removed**: eight unreachable legacy screens (`DashboardScreen`, old `ChatScreen`, `BrowserScreen`, `MemoryScreen`, `SkillsScreen`, `QuickToolsScreen`, `YouTubeScreen`, `AbilityMatrixScreen`) that were superseded by chat + settings pages. Their underlying logic (ability catalog, personal desk parsers) is untouched.

Because Android component class names were already changed in the Marcus rename, re-enable accessibility/notification access after installing if prompted.

### Option A: Android Studio
1. Open `android/` in Android Studio.
2. Build & install on your Android phone via USB/Wireless Debugging (`Build > Build APK(s)`).

### Option B: Automatic Cloud Build via GitHub Actions
1. After tests pass on `main`, the configured release job builds and verifies the signed APK.

For Vercel Brain builds, `brain/package.json` bounds Node to `^22.19.0` so Vercel selects its latest supported 22.x release rather than an open-ended future major. `brain/vercel.json` also unsets Vercel-injected `npm_config_cache_dir` and `NPM_CONFIG_CACHE_DIR` for the install command, avoiding npm 11's unsupported `cache-dir` warning without changing the app's runtime configuration.
2. Download the compiled `jarvis-agent-apk` artifact and sideload `app-release.apk` on your phone.

### Permissions to Enable on Phone
Open **Marcus → Settings → Device access** for the permission shortcuts.

1. **Accessibility Service** (`Marcus Agent`) — lets Marcus read UI elements and tap/type inside third-party apps.
2. **Notification Listener** — lets Marcus read incoming notifications and send background quick-replies.
3. **Unrestricted Battery Usage** — stops Android OEM battery killers (Samsung/Xiaomi/OnePlus) from sleeping the background daemon.
4. **Do Not Disturb & Modify System Settings** — for DND and brightness control.

---

## 4. What Stock Android Allows vs. Restricts

| Capability | Stock Android (No Root) | Notes / Workaround |
|---|---|---|
| Open apps, tap UI, scroll, type text | ✅ Yes (`AccessibilityService`) | Sideload your personal APK; Google Play restricts generic Accessibility apps. |
| Read & auto-reply to notifications | ✅ Yes (`NotificationListenerService`) | Works silently in background via `RemoteInput`. |
| Background schedules & triggers | ✅ Yes (`WorkManager` + Foreground Service) | Disable battery optimization for reliable timing. |
| Cloud tasks (Marcus vault and summaries) | ✅ Yes (even when screen is locked) | Destination labels are internal vault entries, not uploads to Notion or Drive. |
| Interact with UI while PIN-locked | ❌ Blocked by Android OS | Background/cloud/SMS/notification-reply still run; UI taps require unlock. |
| Read Banking / DRM screens | ❌ Blocked (`FLAG_SECURE`) | Android security enforces black frames on banking apps. |
| Toggle Wi-Fi / Mobile Data directly | ⚠️ Restricted on Android 10+ | Use Accessibility on Quick Settings or add **Shizuku** (non-root ADB bridge). |

### Deployment and migration checklist
- Set `JARVIS_OPERATOR_TOKEN` to a unique random secret for authenticated API clients and `JARVIS_DOWNLOAD_PASSWORD` separately for the web download. Set `JARVIS_AUTH_SECRET` (min 32 chars, e.g. `openssl rand -hex 32`) to enable account tokens (`/api/auth/*`); without it account auth fails closed with 503. Registration is owner-controlled: `/api/auth/register` returns 403 unless the caller sends the owner operator Bearer token or the exact `JARVIS_REGISTRATION_CODE` in `inviteCode`. Serve over HTTPS. Local JSON storage is for one Node process only; use Supabase service-role access for serverless deployments.
- The app defaults to `https://marcuss.vercel.app`; a saved custom Brain URL still overrides that default. Use **Settings → Brain pairing → Download JSON**, paste that phone's exact object into `JARVIS_DEVICE_TOKENS`, redeploy, then tap **Pair now**. Manual URL/token editing remains under **Advanced / self-hosted**. Never put a token in chat or hardcode it in the APK. Remove a mapping to revoke it. Old shared tokens are no longer accepted.
- Configure `CRON_SECRET` and install the durable minute trigger in `supabase/schedule.sql` (Vault + Cron + pg_net), or use an external scheduler to call `/api/cron/tick` with `Authorization: Bearer <CRON_SECRET>`. Missed cron minutes expire; overdue one-shot/interval tasks run once on recovery. Occurrences and phone commands are claimed before side effects: after a crash during execution, inspect the result before manually retrying. Sensitive automation runs require individual approval.
- Android: JDK 17 and Android SDK 35; `cd android && ./gradlew testDebugUnitTest assembleDebug`. CI builds debug on PRs. Main publishes the verified release only after tests pass. Configure required reviewers on the `android-release` environment and supply **new** PKCS12 signing material via `JARVIS_KEYSTORE_BASE64`, `JARVIS_STORE_PASSWORD`, `JARVIS_KEY_ALIAS`, `JARVIS_KEY_PASSWORD`. The historical key is compromised: withdraw APKs signed by it and distribute the new certificate fingerprint independently. Without a trusted signing lineage users must uninstall the old app, reinstall, and re-pair; uninstall clears app data.

### Hindi/Hinglish shortcuts (no LLM key required)

| Try this command | Result |
| --- | --- |
| `WhatsApp kholo`, `DND chalu karo`, `brightness 30% karo` | Open the app, enable Do Not Disturb, or change brightness using the existing Android permissions. |
| `Kal subah 8 baje yaad dilana: dawa leni hai` or `कल सुबह ८ बजे याद दिलाना: दवा लेनी है` | Create a one-time reminder for tomorrow at 8 in the Brain’s configured timezone. `Aaj`, `shaam`, `raat` and `HH:MM` also work. |
| `Aaj ki briefing` or `Daily briefing` | See the selected phone’s reported battery, recent unread notifications and enabled schedules for today. |
| `Save routine Study mode: DND chalu karo; brightness 30% karo` | Save two ordered steps through an authenticated API client or paired phone; use `Study mode` or `Run Study mode` from the paired phone. Re-save the same name to replace it. Sensitive actions still require approval. |

For a hosted Brain, reapply `supabase/schema.sql` to add routine storage and configure the scheduler described above. For notifications, pair the phone, install the updated Android app, allow notifications, and keep the bridge connected. **Snooze 10 min** reschedules locally with WorkManager (Android may delay delivery); **Complete** dismisses that occurrence. These buttons are Android notification actions, not web-page controls.

**Command from another app:** On a paired Android phone with notification permission and the foreground bridge active, expand the **MARCUS command bar**, tap **Ask Marcus**, and type a Brain command. A briefing can return in the notification itself. This is explicit input, not always-on microphone monitoring. Sensitive commands still require explicit approval in Marcus chat or another authenticated approval client. The bar is hidden on the lock screen; on a secured phone use Android's PIN/pattern/biometrics first. Device operations that need another app's UI can interrupt the foreground app and cannot be promised to run invisibly.

**Share → Marcus · Iska kaam bana** accepts plain text from another app, or paste it into the follow-up screen. The on-device Hindi/Hinglish/English keyword parser suggests editable checklists, local reminders and confirmation drafts; it does not send source text to the Brain. Select only the suggestions you want. Check actual dates, resolve missing times in 24-hour format, then approve. WorkManager reminders are approximate and require notifications. Open **Kya baaki hai?** to review outstanding items. Sharing a draft opens the system chooser, not a delivery receipt. Only mark it handled after you verify it yourself. Approved excerpts are saved in app-private SQLite (not the encrypted Personal Desk); uninstalling clears them.

**Ask Marcus from Quick Settings (Android 7+):** After pairing, swipe down twice, edit the tiles and drag **Ask Marcus** into the active area. From another app, pull down Quick Settings, tap the tile, type a command (or **Dictate** with your system speech recognizer), review and tap **Send**. Close the small panel to return to the previous app. This shortcut does not require overlay permission or an active bridge notification. Sending requires a reachable Brain; queued device actions still need the bridge and relevant permissions. A secured phone must unlock first. Dictation availability and processing depend on the installed recognizer.

**System assistant gesture:** In Marcus → Settings → Assistant shortcut, choose Marcus in Android’s default assistant picker. This replaces the current default assistant until you change it back. On supported unlocked phones the configured assistant gesture (e.g. long-press Home with button navigation) opens the compact Ask Marcus panel over the current app. Type or dictate, review, then send. Gesture support varies by manufacturer and navigation settings; the Quick Settings tile remains an alternative. This entry point does not read the foreground screen, listen for a wake word, or require draw-over-apps or accessibility access.

**Managed Gemini Flash (optional, explicitly budgeted):** Set `GEMINI_API_KEY` **and** `GEMINI_FLASH_MODEL` as sensitive Brain server environment variables, then deliberately configure every `JARVIS_REMOTE_*` request/token/USD budget and `JARVIS_REMOTE_LLM_ENABLED=true`. Credentials or a model name alone do not enable a request; the default is remote-deny. Known single commands and saved routines stay deterministic and need no model. For unfamiliar immediate requests and compound workflows, the explicitly configured Flash route can propose ordered steps, which are validated before queuing and labeled “Gemini Flash”. Spending/opt-in denials propagate without queuing a fallback action or silently switching providers. Other model/validation failures may use a clearly labeled deterministic fallback; they never select an alternate paid provider. Never put a provider key in the APK or repository.

**Gemini 3.8 compatibility:** Gemini 3 routes omit legacy temperature sampling, default to `low` thinking unless a caller explicitly chooses `medium`/`high`, and preserve function-call IDs, raw part order, and thought signatures across tool turns. Compatibility has local/mocked coverage; deployment and live-model success are separate evidence. See `docs/GEMINI_3_8_PREVIEW.md` and `docs/GEMINI_FREE_TIER_PRODUCTION.md`. A model ID or connected account does not prove model access or Free Tier eligibility, and spending remains separately fail-closed.

**Flash multi-task workflows:** With managed Gemini enabled, combine immediate phone settings and actions using `phir`, `aur`, `then`, `and` or semicolons. Example: `DND chalu karo, phir brightness 30% karo aur Spotify kholo`. Flash proposes 2–8 ordered steps, validated before queuing as one command. Supported: DND, flashlight, brightness, volume, timer, app launch and local notification. No arbitrary scripts or generic screen clicks. The updated handset reports each step and skips remaining steps if one fails; earlier effects are not rolled back. Schedules and saved routines retain their own execution paths. Mixed unsupported requests should be sent as individual commands.

**More phone controls:** `Bluetooth settings kholo`, `Open Wi-Fi settings`, `sound settings kholo` and `battery settings kholo` open the corresponding Android screen. They do not change connectivity or battery settings silently. Flash workflows can combine these screens with play/pause/next/previous media controls and clock alarms (`HH:MM` local time), e.g. `Music pause karo, phir subah 6:30 ka alarm lagao`. The phone needs an installed Clock handler for alarms and an active media session for playback controls; Android may restrict launching screens from the background.

**20 opt-in automation recipes (no Gemini key required):** On the paired phone, ask Marcus to `list automations`, `enable automation charge-ready` or `disable automation charge-ready`. Recipes are bound to the selected device at installation (Auto resolves once). Schedules are stored by the Brain and run through its scheduler. Phone-state recipes use consecutive telemetry samples and fire on entry, not on every heartbeat. Notification keyword recipes depend on notification access, matching app names and notification text; they show local reminders, not automatic messages or payments. Access to DND or system brightness is needed only for recipes changing those settings.

**Conditional multi-step commands:** Prefix `workflow:` to explicitly use Flash's validated 2–8-step planner. Example: `workflow: if battery < 30 then brightness 20%; volume 15% else volume 30%; open Spotify`. `agar … toh … warna …` also works. Supported conditions are battery comparisons, charging, locked and unlocked. The Brain checks the target's stored telemetry at submission time (requires a real phone seen within 60 seconds), sends only the selected branch to Gemini, and queues only validated actions. Omitting `else` skips the workflow when false. This is not a continuous trigger; each branch must describe immediate supported actions, not arbitrary phone UI automation.

---

## 5. Marcus X — Model Layer, Memory, Agent, Proactive (base built)

Marcus X is the model-agnostic agent layer on top of the deterministic planner. **API keys are
env-only** (never in the APK or repo). Keys do **not** activate a model by themselves: every
model tier needs an explicit route and every remote call needs the spending opt-in below.
Without them, deterministic planner, local skills, memory, and validated phone controls remain
available; no proprietary default or silent paid fallback is selected.

### Model routing
| Kaam | Route configuration | Remote behavior |
|---|---|---|
| Router / extraction / classification | `JARVIS_LLM_FAST_MODEL` | fast token cap; no implicit provider |
| Planning, chat, memory writes, briefing | `JARVIS_LLM_SMART_MODEL` | smart token cap; no implicit provider |
| Hard / long-horizon goals | `JARVIS_LLM_FRONTIER_MODEL` | additionally requires `JARVIS_REMOTE_FRONTIER_ENABLED=true` |
| Vision / computer-use | `JARVIS_LLM_VISION_MODEL` | additionally requires `JARVIS_REMOTE_VISION_ENABLED=true`; local OCR is preferred |
| Known commands, routines, schedules | deterministic | no model request |

Set `JARVIS_LLM_MODEL=provider:model` for one explicitly chosen shared route, or set individual
tiers. The `provider:model` form is required for shared/tier routes; a bare model name does not
infer a provider. Provider credentials and model IDs are independent (`ANTHROPIC_API_KEY`/`ANTHROPIC_MODEL`,
`OPENAI_API_KEY`/`OPENAI_MODEL`/`OPENAI_BASE_URL`, `GEMINI_API_KEY`/`GEMINI_FLASH_MODEL`, etc.).
A loopback OpenAI-compatible URL is accounted as local compute; it is not evidence of free cloud
inference. No local model weights are bundled or verified by this repository.

### Memory
- `yaad rakho: …` / `remember …` → facts extract hote hain (model ya deterministic), dedupe ke saath.
- `yaad hai kya …` / `what do you remember` → retrieval (keyword scoring; pgvector Supabase par).
- Paired phone se list/forget; API: `GET|POST|DELETE /api/memory`.
- `jarvis_memories`, `jarvis_profiles` tables (`supabase/schema.sql`).

### Agent (plan → act → verify)
- Novel/compound requests use only an explicitly configured and budget-authorized route; har tool
  ka JSON schema + deterministic validator hai (models arbitrary action nahi bhej sakte).
  Sensitive actions approval maangti hain; budget denial never queues a pretend action.
- `POST /api/agent` `{prompt, deviceId}`; authenticated chat API: `POST /api/chat`.
- `JARVIS_AGENT_MODE=auto` (novel/compound) ya `prefer` (compound par bhi model).

### Proactive
- Goals: `POST /api/goals` `{title}` → model milestones (deterministic fallback ke saath).
- Nudges: `POST /api/proactive/tick` → daily budget ke andar device commands.
- Briefing 2.0: `GET /api/briefing?deviceId=…` (deterministic facts + model polish).

### Perception (base)
- `POST /api/perception/describe` `{imageBase64|imageUrl, prompt}` → structured screen state + summary only after an explicit vision route, `JARVIS_REMOTE_VISION_ENABLED=true`, and spending authorization.
- Android screenshot hook Phase 3 me (brain contract ready hai). Native ML Kit OCR/MediaProjection screen capture is **not implemented or device-verified**; do not describe this endpoint as local OCR or universal screen access.

### Skills (base)
- `GET /api/skills`, `POST /api/skills`, `POST /api/skills/run`.
- Built-in manifests: http webhook (SSRF-guarded), gmail, calendar, spotify, notion, drive, whatsapp.
  OAuth connectors Phase 5 me; abhi `needsConnection` return karte hain.

### Observability & budget
- Har model call `jarvis_traces` me (model, tokens, cost, latency, tool calls); `GET /api/traces`.
  Trace cost is an estimate, not a provider invoice.
- `GET /api/models` masked explicit routes + legacy trace budget + local spending status.
- `GET /api/spending/status` shows request/token/USD accounting and the persistent emergency stop.
  `POST /api/spending/emergency-stop` is operator-only; resume requires
  `confirm:"RESUME_REMOTE_SPENDING"`.
- Remote calls are default-deny. Explicit opt-in requires positive daily/monthly request, token,
  and USD limits plus per-request/USD caps (`JARVIS_REMOTE_*`). Input/output, fast/smart/frontier,
  and vision limits are enforced before fetch; unknown model prices use conservative estimates.
- The ledger is local (`brain/data/spending-ledger.json` by default), not Supabase and not an
  Arena balance. It coordinates processes sharing that file, but isolated serverless filesystems
  cannot provide a global cap. Keep remote disabled unless that limitation is acceptable.
  Loopback records are excluded from remote request/token/USD totals. Corrupt ledgers and a full
  retention window fail closed rather than silently resetting usage.
- Streaming responses retain their reservation until consumed, cancelled, or failed. Provider
  usage events are recorded when present; otherwise the reserved token/cost floor remains charged.
  This is conservative local accounting, not a provider invoice or a distributed billing cap.
- Legacy `JARVIS_BUDGET_DAILY_USD`/`MONTHLY_USD` default to zero (unconfigured), not $20/$300.
  Deterministic tools remain available, but a spending denial is never converted into an agent
  action or a silent provider fallback.

### Marcus Genius / Harness (v4.0 – v4.1)
- `POST /api/agent/run` multi-provider native tool-calling loop with 18 server + 44 phone tools (incl. 19 background in-app browser tools and founder-board tools).
- Frontier presets (`JARVIS_AGENT_PRESET=astra|codex|opus|balanced`), reasoning effort,
  automatic provider/model fallback, deterministic self-verification, optional critic pass,
  tool-failure self-repair, HTTPS in-app browser DOM control, and persistent resumable goals
  (`/api/agent/runs`; chat: `agent goal: …`, `goal resume karo`, `goals dikhao`, `goal pause karo`).
- Keys and spending opt-in stay on the server; nothing is embedded in the APK.
  Full setup and honest limits: [`brain/HARNESS.md`](brain/HARNESS.md).
- **Solo Founder / Developer Pack (v4.3, laptop-free):** one-line quick capture
  (`todo:`, `followup:`, `bug:`, `idea:`, `decision:`, `lead:`, `invoice:`,
  `meeting:`, `note:`), overdue/today/top-3 board, daily wrap, `focus mode 90`
  deep work (DND + busy auto-reply + timer), phone-driven `code_search` +
  `dev_sandbox` (Allow-gated), persistent goals, and an in-app browser
  **Inspect / DevTools** panel (Elements, Console, JS Eval, HTML →
  `browser_inspect`). Deterministic core works offline with no API key.
  Guide: [`brain/FOUNDER.md`](brain/FOUNDER.md).

### Tests
```bash
cd brain && npm test   # llm, memory, agent, marcusx, harness & genius suites included
```

> Poori roadmap aur cost model: `docs/MARCUS_X_PLAN.md`.
