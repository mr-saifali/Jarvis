# Jarvis Personal Browser — full stack setup

Jarvis now has a real in-app browser on Android powered by **Mozilla GeckoView**
(the Firefox engine), plus a Desktop app, a Python backend, and a Dockerized
cloud sandbox. All four share the same HTTPS-only URL/Hinglish resolver and
the same history/bookmarks contract.

| Surface | Stack | Entry point |
| --- | --- | --- |
| Android | Android Studio + Android SDK + Gradle + GeckoView (Gradle dependency) | `android/` |
| Desktop | Electron + Node.js + npm/pnpm | `desktop/` |
| Backend | Python + pip (FastAPI + Uvicorn) | `backend/` |
| Cloud sandbox | Docker + Docker Compose | `Dockerfile`, `docker-compose.yml` |

---

## 1. Android — Android Studio + Android SDK + Gradle + GeckoView

1. Install **Android Studio** (Ladybug or newer) and open `android/`.
2. In SDK Manager install **Android SDK Platform 35**, **Android SDK Build-Tools 35.x**,
   and **JDK 17** (bundled with Android Studio). GeckoView requires **minSdk 26**
   (Android 8.0+); the app is configured with `minSdk = 26`, `compileSdk = 35`,
   `targetSdk = 34`.
3. Set `ANDROID_HOME` (or `ANDROID_SDK_ROOT`) to your SDK folder; Android Studio
   writes `android/local.properties` automatically.
4. Gradle **8.11.1** is pinned in `android/gradle/wrapper/gradle-wrapper.properties`
   and Android Gradle Plugin **8.9.2** in `android/build.gradle.kts`. Use
   `./gradlew` from `android/` — no global Gradle install needed.
5. **GeckoView is integrated through Gradle**, not a downloaded AAR committed
   to the repo:

   `android/settings.gradle.kts` adds Mozilla's Maven repo:
   ```kotlin
   dependencyResolutionManagement {
       repositories {
           google()
           mavenCentral()
           maven { url = uri("https://maven.mozilla.org/maven2/") }
       }
   }
   ```
   `android/gradle.properties` pins the release channel/version:
   ```properties
   geckoviewVersion=145.0.20251118022223
   ```
   `android/app/build.gradle.kts` declares the dependency (excluding Kotlin
   stdlib so it does not bump the Kotlin compiler):
   ```kotlin
   implementation("org.mozilla.geckoview:geckoview:${project.property("geckoviewVersion")}") {
       exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
   }
   ```
   To update the engine, change `geckoviewVersion` to a newer build from
   <https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/> and
   re-sync Gradle.

6. Run on a device or emulator:
   ```bash
   cd android
   ./gradlew testDebugUnitTest assembleDebug
   ./gradlew installDebug
   ```
   Or press **Run ▶** in Android Studio.

**Where the browser lives in the app:** the globe icon in chat's top bar opens
the full-screen `JarvisBrowserScreen`. Saying/typing
`"browser me YouTube pe cricket dikhao"` or `"Jarvis browser kholo"` in chat
also opens it locally (via `JarvisBrowserBridge`), with an honest Android
receipt. `JarvisGeckoRuntime` holds one process-wide GeckoRuntime; each tab
gets its own `GeckoSession` (private mode uses `usePrivateMode(true)`).
History and bookmarks are stored in SharedPreferences on the phone; when
paired, natural-language queries optionally call the existing read-only Brain
`/api/agent/browser/resolve` endpoint for NCERT/book/app deep links and fall
back to the on-device resolver offline. Only HTTPS is loaded; site permission
requests are denied by default.

> Note: this development sandbox has no Android Studio, Android SDK or Docker
> daemon, so Android builds are verified by GitHub Actions CI
> (`.github/workflows/build-apk.yml`), which also signs the release APK.

---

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

## Verification checklist

- `npm test` in `brain/` — Brain suite.
- `cd android && ./gradlew testDebugUnitTest assembleDebug` — Java/Kotlin unit
  tests (incl. `JarvisBrowserResolverTest`) and GeckoView APK assembly.
- `cd desktop && npm test` — desktop resolver tests.
- `cd backend && python -m unittest discover -s tests -v` — Python API tests.
- `docker compose up --build` / `curl http://127.0.0.1:8080/health`.
