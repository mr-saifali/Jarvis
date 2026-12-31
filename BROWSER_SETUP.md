# Jarvis Personal Browser — full stack setup

Jarvis now has a real in-app browser on Android using the **system Android
WebView** (keeps the APK light, ≈33 MB), plus an optional background **Arena AI
bridge**, a Desktop app, a Python backend, and a Dockerized cloud sandbox. All
share the same HTTPS-only URL/Hinglish resolver and history/bookmarks contract.

| Surface | Stack | Entry point |
| --- | --- | --- |
| Android | Android Studio + Android SDK + Gradle + Android WebView | `android/` |
| Desktop | Electron + Node.js + npm/pnpm | `desktop/` |
| Backend | Python + pip (FastAPI + Uvicorn) | `backend/` |
| Cloud sandbox | Docker + Docker Compose | `Dockerfile`, `docker-compose.yml` |

---

## 1. Android — Android Studio + Android SDK + Gradle + WebView

1. Install **Android Studio** (Ladybug or newer) and open `android/`.
2. In SDK Manager install **Android SDK Platform 35**, **Android SDK Build-Tools 35.x**,
   and **JDK 17** (bundled with Android Studio). Configured with
   `minSdk = 24`, `compileSdk = 35`, `targetSdk = 34`.
3. Set `ANDROID_HOME` (or `ANDROID_SDK_ROOT`) to your SDK folder; Android Studio
   writes `android/local.properties` automatically.
4. Gradle **8.7** is pinned in `android/gradle/wrapper/gradle-wrapper.properties`
   and Android Gradle Plugin **8.5.2** in `android/build.gradle.kts`. Use
   `./gradlew` from `android/` — no global Gradle install needed.
5. Run on a device or emulator:
   ```bash
   cd android
   ./gradlew testDebugUnitTest assembleDebug
   ./gradlew installDebug
   ```
   Or press **Run ▶** in Android Studio.

**Where the browser lives:** the globe icon in chat's top bar opens the
full-screen `JarvisBrowserScreen` (tabs, back/forward/reload, HTTPS-only
address/search bar, voice search, local history/bookmarks, private mode).
Saying/typing `"browser me YouTube pe cricket dikhao"` or `"Jarvis browser kholo"`
opens it locally via `JarvisBrowserBridge` with an honest Android receipt.
History and bookmarks are stored in SharedPreferences on the phone; when
paired, natural-language queries optionally call the read-only Brain
`/api/agent/browser/resolve` endpoint for NCERT/book/app deep links and fall
back to the on-device resolver offline.

### Marcus background browser (v4.2.0 — full human-like control)
Marcus can now drive the in-app browser **in the background** without taking
over the screen or focus: hidden 1×1 WebView tabs (up to 6) live on the same
`TYPE_APPLICATION_OVERLAY` / `FLAG_NOT_FOCUSABLE` root used by the island and
Arena bridge, and share the visible browser's cookie profile (one login works
in both).

- Trigger from chat: `background me Amazon pe earphone dhoondo`, or any agent
  prompt that needs a web page. `browser dikhao` brings the current background
  page to the visible Jarvis Browser; `browser background me jao` hides it again.
- 19 browser tools: `browser_navigate`, `browser_wait`, `browser_read_dom`,
  `browser_click` (by index / visible text / selector), `browser_fill`,
  `browser_press`, `browser_select`, `browser_check`, `browser_hover`,
  `browser_scroll` (amount / to element / bottom), `browser_page_text`,
  `browser_find`, `browser_extract` (links / forms / headings / tables / text),
  `browser_back`, `browser_forward`, `browser_reload`, `browser_tabs`
  (list / new / switch / close), `browser_show`, `browser_hide`.
- Safety: HTTPS-only, no password/OTP/PIN/card typing, no file uploads,
  heads-up Allow for send/pay/submit/delete clicks, no hidden dialogs or
  permissions. CAPTCHA, file upload and login walls require the user in the
  visible browser (`browser dikhao`). Background visits are recorded in local
  browser history so the user can audit them.
- Honest limits: no visual screenshot/OCR of hidden tabs (verification is
  text/DOM based); dynamic JS-heavy sites, Arena DOM and OAuth flows need
  real-device tuning. Nothing is claimed as done until a read tool confirms it.

### Inspect / DevTools panel in the in-app browser (v4.3.0)
The browser toolbar now has a **Code / Inspect** button. It opens a local
user-triggered DevTools sheet with:
- **Elements** — visible DOM tree (tag, id, classes, ARIA/data attributes, text), tap a line to inspect it;
- **Console** — live `WebChromeClient` console messages, page errors and failed loads;
- **Eval** — run any JavaScript expression on the current HTTPS page and see the result;
- **HTML** — current `outerHTML` (up to 24k chars).

Tap **"Marcus ko bhej"** to save the current snapshot on-device; in chat say
`"inspect report dekho"` and Marcus reads it with the `browser_inspect` tool
(no third-party upload). Inspector is never auto-run by the AI and is
HTTPS-only.

### Arena AI background bridge (optional, no extra APK weight)
The visible Jarvis browser and the hidden background WebView share the same
Android WebView cookie profile, so **log into `arena.ai` with GitHub once**
in Jarvis Browser (`"browser me arena kholo"`). After that:
- `"Arena ko ye prompt do: <prompt>"` submits the prompt from a hidden 1×1
  WebView attached to Jarvis's existing island overlay
  (`TYPE_APPLICATION_OVERLAY`, `FLAG_NOT_FOCUSABLE`), so your screen and
  regular browser stay free and no other app loses focus.
- `"Arena ka status btao"` / `"abhi btao Arena kaisa kaam kar raha hai"`
  reports the saved + freshly read status (`sending`, `waiting`, `done` with
  reply text, or `needs_login`) in Marcus chat, even if the process restarted.
- `ArenaBackgroundBridge` uses adaptive JS DOM probing for the prompt box,
  Send button and reply container; Arena markup or GitHub OAuth changes can
  require tuning on a real device. No completion is ever claimed until a new
  reply is actually read.

> Note: this development sandbox has no Android Studio, Android SDK or Docker
> daemon, so Android builds are verified by GitHub Actions CI
> (`.github/workflows/build-apk.yml`), which also signs the release APK.

## 2. Desktop — Electron + Node.js + npm/pnpm

Requires **Node.js 18+** and either **npm** or **pnpm**.

```bash
cd desktop
npm install          # or: pnpm install
npm start            # or: pnpm start
npm test             # resolver unit tests (node --test)
```

Optional read-only Brain URL resolution (same as Android):
```bash
JARVIS_BRAIN_URL=https://marcuss.vercel.app JARVIS_DEVICE_TOKEN=... npm start
```

`desktop/main.js` creates one `BrowserView` per tab (Chromium via Electron),
blocks non-HTTPS requests at the `session.webRequest` layer, persists history
and bookmarks in `app.getPath('userData')/jarvis-browser.json`, and supports
tabs, back/forward/reload, home, bookmarks, history, share, private mode and
keyboard shortcuts (`Ctrl+L`, `Ctrl+T`, `Ctrl+W`, `Alt+Left/Right`).
`desktop/renderer/resolver.js` mirrors the Android resolver so Hinglish
commands work identically.

---

## 3. Python backend — Python + pip

Requires **Python 3.11+** and **pip**.

```bash
cd backend
python3 -m venv .venv
. .venv/bin/activate          # Windows: .venv\Scripts\activate
pip install -r requirements.txt
uvicorn app:app --host 127.0.0.1 --port 8080
python -m unittest discover -s tests -v
```

Endpoints:
- `GET /health`
- `POST /api/browser/resolve` → `{ "query": "youtube pe cricket" }` → `{ ok, url, source }`
  (`useBrain: true` calls the existing Brain `/api/agent/browser/resolve` when
  `JARVIS_DEVICE_TOKEN` is set).
- `GET/POST/DELETE /api/browser/history` and `GET/POST/DELETE /api/browser/bookmarks`
  (SQLite at `JARVIS_BROWSER_DB`, default `/tmp/jarvis_browser.db`; HTTPS only).

Environment variables: `JARVIS_BROWSER_DB`, `JARVIS_BRAIN_URL`,
`JARVIS_DEVICE_TOKEN`, `JARVIS_ALLOWED_ORIGINS` (comma-separated CORS origins;
default `app://.,http://localhost:5173`). No token is ever logged.

---

## 4. Cloud sandbox — Docker

Requires **Docker Engine** + **Docker Compose v2**.

```bash
docker compose up --build -d
curl http://127.0.0.1:8080/health

# Offline, network-isolated sandbox check:
docker compose --profile test run --rm sandbox-check
```

`Dockerfile` uses `python:3.12-slim`, installs via `pip`, drops to a non-root
`jarvis` user, and exposes port 8080. `docker-compose.yml` hardens the service
with `read_only: true`, `cap_drop: ALL`, `no-new-privileges:true`, `pids_limit`,
memory/CPU limits, a tmpfs `/tmp`, and a loopback-only published port.
`JARVIS_DEVICE_TOKEN` is passed from the host environment only when you set it.
This is container-level isolation, not a full VM/browser sandbox.

---

## 5. Optional Obscura engine for agent searches (Chrome/WebView unchanged)

The visible Jarvis Browser, background WebView tabs, Chrome handoff and
multi-screen panes stay exactly as they are. Only the agent's `web_search` and
`read_web_page` tools can optionally use [Obscura](https://github.com/h4ckf0r0day/obscura),
a lightweight headless Rust browser engine (V8, CDP, stealth/tracker blocking,
private-IP SSRF guard) that loads pages far faster than headless Chrome.

Run Obscura on the same host as the Brain (local Docker or bare binary), then
set Brain env (never in the APK):

```bash
# CLI mode (simplest):
OBSCURA_BIN=/usr/local/bin/obscura
# or CDP mode against `obscura serve --port 9222 --stealth`:
OBSCURA_CDP_URL=ws://127.0.0.1:9222/devtools/browser
OBSCURA_CDP_TOKEN=<optional token>
OBSCURA_TIMEOUT_MS=8000
```

`brain/src/skills/obscura.mjs` enforces public http(s) URLs only, caps output
at 2 MB and applies a hard timeout. If Obscura is missing or errors,
`web_search` falls back to DuckDuckGo and `read_web_page` falls back to
`fetchPublic` automatically — the agent never loses web access. Vercel
serverless cannot ship the native Rust binary, so leave these env vars unset
there (or point them at a trusted self-hosted Obscura endpoint).

`GET /api/obscura/status` reports `{ enabled, mode, ... }` without exposing
tokens (requires the normal device/owner auth).

---

## Verification checklist

- `npm test` in `brain/` — Brain suite.
- `cd android && ./gradlew testDebugUnitTest assembleDebug` — Java/Kotlin unit
  tests (incl. `JarvisBrowserResolverTest`, `ArenaCommandParserTest`) and WebView APK assembly.
- `cd desktop && npm test` — desktop resolver tests.
- `cd backend && python -m unittest discover -s tests -v` — Python API tests.
- `docker compose up --build` / `curl http://127.0.0.1:8080/health`.
