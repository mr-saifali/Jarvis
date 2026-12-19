# MARCUS — Android AI Agent & Background Automation System

A complete **Hybrid Architecture** that connects your Android phone to an AI command & scheduling brain:
- **Voice & Natural Language Commands** ("Open WhatsApp and message Mom...", "Turn on DND and set brightness to 25%")
- **Background Schedules** (Cron expressions like `Every weekday at 8:30 AM...`, intervals, or one-shot timers)
- **Event-Driven Automation Rules** ("When battery < 20%...", "When I receive a WhatsApp from Mom...")
- **Cloud Workflows** (Summarize notifications and save notes in the Marcus vault)

---

## Project Structure

```
Jarvis/
├── brain/        # Node.js 20+ API, Scheduler, Planner & private APK download app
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
   - `JARVIS_DEVICE_TOKENS` for paired phones
   - Optional `JARVIS_APK_URL` when the default GitHub release URL is not suitable
3. Verify `GET /api/health` returns `{"ok":true,"service":"jarvis-brain","marcusX":true,"supabase":true,...}` and test both a wrong and the correct download password. The password is verified on the server and is never embedded in the page.

The download cookie does not grant GitHub permissions. If the repository or release is private, recipients also need access to that GitHub release, or the APK URL must point to an artifact they are authorized to access.

### One-phone QR pairing (recommended)

QR enrollment is for **one Android phone now**; additional-device management is intentionally not included. A trusted computer or second screen is needed only to display the QR. Install the APK build that contains the scanner first.

1. On the phone, open **Marcus → Settings → Brain pairing** and tap **Copy ID**.
2. On the trusted computer, open **`tools/pairing/index.html`** directly in a current browser. The single HTML file works offline—no server, install, account, external script, browser storage, or network request. Paste the Device ID and confirm the HTTPS Brain URL (`https://marcuss.vercel.app` by default), then tap **Generate private QR & Vercel JSON**. See `tools/pairing/README.md` for the detailed guide.
3. Copy the generated JSON into **Vercel → your project → Settings → Environment Variables → `JARVIS_DEVICE_TOKENS`**, select the appropriate environment(s), save, and **redeploy**. For an existing multi-device object, merge only this phone's entry rather than replacing the other mappings. The generator cannot update Vercel for you.
4. After deployment finishes, tap **Scan pairing QR** in the phone's **Brain pairing** section. Allow camera access, scan the computer screen, verify the full Brain URL and Device ID, then tap **Save & connect**. The scanner rejects a QR for a different Device ID and asks before replacing saved credentials.
5. Check the reported result. Device registration acceptance, background-bridge start, and heartbeat acknowledgement are separate states. If registration fails, verify the Vercel JSON and deployment before retrying; do not assume the phone is paired.
6. Tap **Clear private output** on the computer. The QR and JSON contain a password-like token—never screenshot, share, commit, print, or send them in chat.

The generator only creates a random credential locally; it becomes valid only when you authorize that exact Device ID/token mapping in Vercel and redeploy. There is **no public token-minting endpoint**, no shared token embedded in the APK, and no change to authenticated register/heartbeat/poll/ack. Existing private `SharedPreferences` persistence and manual/custom HTTPS self-hosted configuration remain available. QR enrollment requires HTTPS; other manual local setups must follow Android's cleartext-network restrictions.

To revoke cloud access, remove or replace the phone's `JARVIS_DEVICE_TOKENS` mapping and redeploy. To remove local pairing, clear both **Brain URL** and **Pairing token**, then tap **Remove pairing**; this clears the token and restores the default URL. Uninstalling/clearing app data can change the Device ID, so generate a fresh QR afterward. Local-only mode still avoids Brain pairing but loses cloud-dependent chat, schedules, and control.

---

## 3. Build & Install the Native Android App (`android/`)

### Option A: Android Studio
1. Open `android/` in Android Studio.
2. Build & install on your Android phone via USB/Wireless Debugging (`Build > Build APK(s)`).

### Option B: Automatic Cloud Build via GitHub Actions
1. After tests pass on `main`, the configured release job builds and verifies the signed APK.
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
- Set `JARVIS_OPERATOR_TOKEN` to a unique random secret for authenticated API clients and `JARVIS_DOWNLOAD_PASSWORD` separately for the web download. Serve over HTTPS. Local JSON storage is for one Node process only; use Supabase service-role access for serverless deployments.
- The app defaults to `https://marcuss.vercel.app`; a saved custom Brain URL still overrides that default. Use the one-phone QR flow above for the easiest setup. Manual alternative: read the phone's ID in **Marcus → Settings**, generate a separate token (`openssl rand -hex 32`), configure `JARVIS_DEVICE_TOKENS` as a JSON object mapping IDs to tokens, redeploy, and enter the matching URL/token locally. Never put a token in chat or hardcode it in the APK. Remove a mapping to revoke it. Old shared tokens are no longer accepted.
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

**Managed Gemini Flash (optional):** Set `GEMINI_API_KEY` as a sensitive Brain server environment variable and redeploy. This selects `gemini-2.5-flash` (override with `GEMINI_FLASH_MODEL`) instead of the configured Brain model route. Known single commands and saved routines do not need Gemini. For unfamiliar immediate requests and compound workflows, the Brain asks Flash for ordered steps, validates tools and parameters, and labels the returned plan “Gemini Flash”. Provider or validation failures do not queue a pretend notification. Remove the variable and redeploy to disable this mode. Never put a provider key in the APK or repository.

**Flash multi-task workflows:** With managed Gemini enabled, combine immediate phone settings and actions using `phir`, `aur`, `then`, `and` or semicolons. Example: `DND chalu karo, phir brightness 30% karo aur Spotify kholo`. Flash proposes 2–8 ordered steps, validated before queuing as one command. Supported: DND, flashlight, brightness, volume, timer, app launch and local notification. No arbitrary scripts or generic screen clicks. The updated handset reports each step and skips remaining steps if one fails; earlier effects are not rolled back. Schedules and saved routines retain their own execution paths. Mixed unsupported requests should be sent as individual commands.

**More phone controls:** `Bluetooth settings kholo`, `Open Wi-Fi settings`, `sound settings kholo` and `battery settings kholo` open the corresponding Android screen. They do not change connectivity or battery settings silently. Flash workflows can combine these screens with play/pause/next/previous media controls and clock alarms (`HH:MM` local time), e.g. `Music pause karo, phir subah 6:30 ka alarm lagao`. The phone needs an installed Clock handler for alarms and an active media session for playback controls; Android may restrict launching screens from the background.

**20 opt-in automation recipes (no Gemini key required):** On the paired phone, ask Marcus to `list automations`, `enable automation charge-ready` or `disable automation charge-ready`. Recipes are bound to the selected device at installation (Auto resolves once). Schedules are stored by the Brain and run through its scheduler. Phone-state recipes use consecutive telemetry samples and fire on entry, not on every heartbeat. Notification keyword recipes depend on notification access, matching app names and notification text; they show local reminders, not automatic messages or payments. Access to DND or system brightness is needed only for recipes changing those settings.

**Conditional multi-step commands:** Prefix `workflow:` to explicitly use Flash's validated 2–8-step planner. Example: `workflow: if battery < 30 then brightness 20%; volume 15% else volume 30%; open Spotify`. `agar … toh … warna …` also works. Supported conditions are battery comparisons, charging, locked and unlocked. The Brain checks the target's stored telemetry at submission time (requires a real phone seen within 60 seconds), sends only the selected branch to Gemini, and queues only validated actions. Omitting `else` skips the workflow when false. This is not a continuous trigger; each branch must describe immediate supported actions, not arbitrary phone UI automation.

---

## 5. Marcus X — Model Layer, Memory, Agent, Proactive (base built)

Marcus X is the model-agnostic agent layer on top of the deterministic planner. **API keys are
env-only** (never in the APK or repo). Keys daalte hi ye active ho jaata hai; bina keys bhi
Marcus pura kaam karta hai (deterministic planner + graceful fallback).

### Model routing
| Kaam | Default model | Env override |
|---|---|---|
| Router / extraction / classification | Claude Haiku 5.5 | `JARVIS_LLM_FAST_MODEL` |
| Planning, chat, memory writes, briefing | Claude Opus 5.5 | `JARVIS_LLM_SMART_MODEL` |
| Hard / long-horizon goals | Claude Fable 5.2 | `JARVIS_LLM_FRONTIER_MODEL` |
| Vision / computer-use | GPT-6 Astra | `JARVIS_LLM_VISION_MODEL` |
| Known commands, routines, schedules | deterministic (no model, $0) | — |

Providers: Anthropic (`ANTHROPIC_API_KEY`), OpenAI (`OPENAI_API_KEY`, `OPENAI_BASE_URL`),
Google (`GEMINI_API_KEY`), Meta (`META_API_KEY`). Koi bhi subset chalega.

### Memory
- `yaad rakho: …` / `remember …` → facts extract hote hain (model ya deterministic), dedupe ke saath.
- `yaad hai kya …` / `what do you remember` → retrieval (keyword scoring; pgvector Supabase par).
- Paired phone se list/forget; API: `GET|POST|DELETE /api/memory`.
- `jarvis_memories`, `jarvis_profiles` tables (`supabase/schema.sql`).

### Agent (plan → act → verify)
- Novel/compound requests Opus/Fable plan karta hai; har tool ka JSON schema + deterministic
  validator hai (models arbitrary action nahi bhej sakte). Sensitive actions approval maangti hain.
- `POST /api/agent` `{prompt, deviceId}`; authenticated chat API: `POST /api/chat`.
- `JARVIS_AGENT_MODE=auto` (novel/compound) ya `prefer` (compound par bhi model).

### Proactive
- Goals: `POST /api/goals` `{title}` → model milestones (deterministic fallback ke saath).
- Nudges: `POST /api/proactive/tick` → daily budget ke andar device commands.
- Briefing 2.0: `GET /api/briefing?deviceId=…` (deterministic facts + model polish).

### Perception (base)
- `POST /api/perception/describe` `{imageBase64|imageUrl, prompt}` → structured screen state + summary.
- Android screenshot hook Phase 3 me (brain contract ready hai).

### Skills (base)
- `GET /api/skills`, `POST /api/skills`, `POST /api/skills/run`.
- Built-in manifests: http webhook (SSRF-guarded), gmail, calendar, spotify, notion, drive, whatsapp.
  OAuth connectors Phase 5 me; abhi `needsConnection` return karte hain.

### Observability & budget
- Har model call `jarvis_traces` me (model, tokens, cost, latency, tool calls); `GET /api/traces`.
- `GET /api/models` masked config + budget status. Budget caps: `JARVIS_BUDGET_DAILY_USD`,
  `JARVIS_BUDGET_MONTHLY_USD`, `JARVIS_BUDGET_HARD_STOP`. Over-budget par deterministic mode.

### Tests
```bash
cd brain && npm test   # llm, memory, agent, marcusx API suites included
```

> Poori roadmap aur cost model: `docs/MARCUS_X_PLAN.md`.
