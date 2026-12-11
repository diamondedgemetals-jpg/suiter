# Suiter Backend Architecture, Local Run & Render Deployment Guide

This guide covers the architecture, local development, manual Render deployment, Android base URL configuration, privacy/data flow, cost separation, and remaining production hardening for the Suiter Kotlin/Ktor backend (`backend/`).

---

## 1. Architecture Overview

```text
+----------------------------------+
|  Suiter Android App (app/)       |
|  - Local SharedPreferences       |
|    ("suiter_user_dossier")       |
|  - PhotoAttachmentHelper         |
|    (max 1024px JPEG, EXIF strip) |
|  - Retrofit 2.12 + Moshi 1.15.2  |
+----------------+-----------------+
                 |
                 | HTTPS (Release) / http://10.0.2.2:8080 (Debug Emulator)
                 v
+----------------------------------+
|  Suiter Ktor Backend (backend/)  |
|  - Render Web Service (Docker)   |
|  - Binds 0.0.0.0:$PORT           |
|  - Streaming byte caps & magic-  |
|    byte image validation         |
|  - Per-IP in-memory RateLimiter  |
|  - Zero disk persistence         |
+----------------+-----------------+
                 |
                 | HTTPS + x-goog-api-key header
                 v
+----------------------------------+
|  Google Gemini REST API          |
|  generativelanguage.googleapis   |
|  (.com/v1beta/models/...         |
|   :generateContent)              |
+----------------------------------+
```

- **Isolation**: `backend/` is an independent Gradle project (`backend/settings.gradle.kts`, `backend/build.gradle.kts`) excluded from the root Android `settings.gradle.kts`. Building or containerizing the backend does not require the Android SDK or AGP.
- **No Secret Leakage**: `GEMINI_API_KEY` and `API_SHARED_TOKEN` live only in server runtime environment variables. `app/build.gradle.kts` explicitly adds `GEMINI_API_KEY`, `API_SHARED_TOKEN`, and `SUITER_BACKEND_URL` to `secrets.ignoreList` so root `.env` files never inject backend secrets into Android `BuildConfig`.

---

## 2. Environment Variables (Names Only)

All runtime configuration is read in `backend/src/main/kotlin/com/suiter/backend/config/AppConfig.kt` (see `backend/.env.example` for template placeholders):

| Variable Name | Required | Default | Purpose |
|---|---|---|---|
| `PORT` | No (Render injects automatically) | `8080` | HTTP listen port (`0.0.0.0:$PORT`) |
| `GEMINI_API_KEY` | Yes for `/v1/*` routes | *(empty)* | Google Gemini API key sent via `x-goog-api-key` header. If unset, `GET /health` still returns `200 OK` and `/v1/*` returns `503 PROVIDER_UNAVAILABLE`. |
| `GEMINI_MODEL` | No | `gemini-2.5-flash` | Gemini model ID used in `:generateContent` requests |
| `GEMINI_TIMEOUT_MS` | No | `35000` | Upstream Gemini request/socket timeout in ms (clamped `1000..120000`; text endpoints cap at `25000`) |
| `RATE_LIMIT_PER_MINUTE` | No | `20` | Max AI requests per client IP per rolling 60s window |
| `RATE_LIMIT_DAILY_MAX` | No | `200` | Max AI requests per client IP per 24h window |
| `TRUST_PROXY_HEADERS` | No | `true` | Parses the **rightmost** non-empty IP in `X-Forwarded-For` (proxy-appended client IP behind Render, preventing client header spoofing); falls back to socket remote host when `false` or absent |
| `AUTH_MODE` | No | `none` | `none` (preserves current unauthenticated app flow) or `shared_token` (requires `Authorization: Bearer ...` on `/v1/*`) |
| `API_SHARED_TOKEN` | Only if `AUTH_MODE=shared_token` | *(empty)* | Shared bearer token for optional staging lock-down; server refuses to start if `AUTH_MODE=shared_token` and this is blank |

> **Security Reminder**: Never commit `backend/.env` or real API keys/tokens. `backend/.env` is listed in root `.gitignore` and `backend/.dockerignore`.

---

## 3. Local Backend Startup & Testing

### 3.1 Run Backend Unit & Integration Tests

From the repository root:

```bash
# macOS / Linux (using system Gradle 8.14+ / 9.x and JDK 21)
gradle -p backend test --no-daemon
```

On Windows PowerShell in this workspace (where `gradlew` is absent and Gradle `9.3.1` + JDK `21` are installed):

```powershell
& "C:\Users\Sarah Houle\.gradle\wrapper\dists\gradle-9.3.1-bin\23ovyewtku6u96viwx3xl3oks\gradle-9.3.1\bin\gradle.bat" `
  -p backend test --no-daemon `
  "-Dorg.gradle.java.home=C:\Program Files\Microsoft\jdk-21.0.12.8-hotspot" `
  "-Dorg.gradle.java.installations.auto-download=false"
```

### 3.2 Run the Backend Locally

1. Copy `backend/.env.example` to `backend/.env` (for local reference only; Gradle does not auto-load `.env`, so export variables into your shell before running) and set `GEMINI_API_KEY` in your shell session.
2. Start the server on `PORT=8080`:

```powershell
# PowerShell example (set your key in the current session only; never commit it)
$env:PORT = "8080"
$env:GEMINI_API_KEY = "<your-gemini-api-key>"

& "C:\Users\Sarah Houle\.gradle\wrapper\dists\gradle-9.3.1-bin\23ovyewtku6u96viwx3xl3oks\gradle-9.3.1\bin\gradle.bat" `
  -p backend run --no-daemon `
  "-Dorg.gradle.java.home=C:\Program Files\Microsoft\jdk-21.0.12.8-hotspot" `
  "-Dorg.gradle.java.installations.auto-download=false"
```

On macOS / Linux:

```bash
export PORT=8080
export GEMINI_API_KEY="<your-gemini-api-key>"
gradle -p backend run --no-daemon
```

### 3.3 Verify Health & Endpoint Responses Locally

```bash
curl -i http://localhost:8080/health
```

Expected response (`200 OK`):

```json
{"status":"ok","service":"suiter-backend","version":"v1"}
```

Test a JSON endpoint (for example `/v1/bio/rewrites`):

```bash
curl -i -X POST http://localhost:8080/v1/bio/rewrites \
  -H "Content-Type: application/json" \
  -d '{"originalBio":"Weekend trail runner and espresso nerd.","platform":"HINGE"}'
```

When running the Android app in the **Android Emulator** (`debug` build), it automatically connects to `http://10.0.2.2:8080/`, which forwards to `http://localhost:8080/` on your host machine.

---

## 4. Manual Render Dashboard Deployment Steps

The repository includes `render.yaml` and `backend/Dockerfile`. You can either deploy via **Render Blueprint** (pointing Render at `render.yaml`) or configure the Web Service manually in the Render Dashboard using the exact steps below:

1. **Sign in to Render** and click **New +** -> **Web Service**.
2. **Connect Repository & Branch**:
   - Select the Git repository (`diamondedgemetals-jpg/suiter` or your fork).
   - Choose your deployment branch (e.g., `main`).
3. **Configure Service Settings**:
   - **Name**: `suiter-backend` (or your preferred service name).
   - **Region**: Choose a region close to your users.
   - **Root Directory**: `.` (repository root, matching `render.yaml`).
   - **Runtime / Language**: `Docker`.
   - **Dockerfile Path**: `backend/Dockerfile`.
   - **Docker Build Context Directory**: `backend`.
   - *(Note: If you instead set Root Directory to `backend`, set Dockerfile Path to `Dockerfile` and Docker Build Context Directory to `.`. Keeping Root Directory `.` with `backend/Dockerfile` and context `backend` matches `render.yaml` directly.)*
   - **Instance Type / Plan**: Select **Free** (for initial testing/staging) or a paid plan (for production uptime without spin-down).
4. **Configure Health Check**:
   - **Health Check Path**: `/health`
5. **Add Environment Variables** (under **Environment** -> **Add Environment Variable**; use variable names only and enter secret values directly in the Render Dashboard):
   - `GEMINI_API_KEY`: *(required secret — paste your Google Gemini API key in Render Dashboard; never commit to Git)*
   - `GEMINI_MODEL`: `gemini-2.5-flash`
   - `GEMINI_TIMEOUT_MS`: `35000`
   - `RATE_LIMIT_PER_MINUTE`: `20`
   - `RATE_LIMIT_DAILY_MAX`: `200`
   - `TRUST_PROXY_HEADERS`: `true`
   - `AUTH_MODE`: `none` *(or `shared_token` if locking down a staging instance)*
   - `API_SHARED_TOKEN`: *(only required if `AUTH_MODE=shared_token`; leave unset when `AUTH_MODE=none`)*
   - *(Note: `PORT` is automatically injected by Render at runtime, typically `10000`, and `Application.kt` binds `0.0.0.0:$PORT` automatically. `backend/Dockerfile` also sets `JAVA_OPTS="-XX:MaxRAMPercentage=65.0 -XX:+UseSerialGC"` to fit comfortably within `512 MB` RAM.)*
6. **Deploy & Retrieve Service URL**:
   - Click **Create Web Service** (or **Deploy**).
   - Wait for the Docker build (`gradle:8.14.3-jdk21` -> `eclipse-temurin:21-jre-alpine` non-root `suiter` user) and `/health` check to turn green.
   - Copy the HTTPS service URL shown at the top of the Render service page, formatted as:
     `https://<your-service-name>.onrender.com`
   - Verify remotely:
     ```bash
     curl -i https://<your-service-name>.onrender.com/health
     ```

### Optional: Blueprint (`render.yaml`) Option

Instead of manual entry, you can click **New +** -> **Blueprint** in Render, connect the repository containing root `render.yaml`, and Render will pre-populate the service settings and non-secret environment variables (`GEMINI_MODEL`, `GEMINI_TIMEOUT_MS`, `AUTH_MODE`, `RATE_LIMIT_PER_MINUTE`, `RATE_LIMIT_DAILY_MAX`, `TRUST_PROXY_HEADERS`), prompting you in the dashboard to supply `GEMINI_API_KEY` (and `API_SHARED_TOKEN` if needed) because both are marked `sync: false`.

---

## 5. Configuring the Android App (`SUITER_BACKEND_URL`)

In `app/build.gradle.kts`, the Android app reads `SUITER_BACKEND_URL` from either a Gradle project property (`-PSUITER_BACKEND_URL=...`) or an environment variable (`SUITER_BACKEND_URL`), and injects it into `BuildConfig.SUITER_BACKEND_URL`:

- **Debug builds (`debug`)**:
  - Default when `SUITER_BACKEND_URL` is unset: `http://10.0.2.2:8080/`
  - `app/src/debug/res/xml/network_security_config.xml` and `app/src/debug/AndroidManifest.xml` permit cleartext HTTP **only** to loopback hosts (`10.0.2.2`, `localhost`, `127.0.0.1`).
  - To point a debug build at your deployed Render service:
    ```bash
    gradle assembleDebug -PSUITER_BACKEND_URL=https://<your-service-name>.onrender.com/
    ```
- **Release builds (`release`)**:
  - Default when `SUITER_BACKEND_URL` is unset: `""` (empty; `SuiterRemoteDataSource` safely returns a `BACKEND_NOT_CONFIGURED` error without crashing or constructing an invalid Retrofit client).
  - `SuiterBackendConfig.validateBaseUrl(url, isDebug = false)` **strictly requires `https://`** in release builds (cleartext `http://` is rejected).
  - Supply your Render HTTPS URL at build time via Gradle property or environment variable (do not commit a private/deployment URL unless intentionally public):
    ```bash
    gradle assembleRelease -PSUITER_BACKEND_URL=https://<your-service-name>.onrender.com/
    ```

---

## 6. Verified Render Free-Tier Behavior & Caveats

When running on Render's **Free** web service tier:

- **Compute & Memory**: `512 MB` RAM and `0.1` shared CPU. `backend/Dockerfile` configures `-XX:MaxRAMPercentage=65.0 -XX:+UseSerialGC` and streaming byte caps (`64 KB` JSON / `2 MB` per photo / `10 MB` multipart) to avoid out-of-memory crashes.
- **Automatic Spin-Down & Cold Starts**: Free web services spin down after **15 minutes** of inactivity. The next incoming request triggers a cold start that typically takes **30–50+ seconds**. Android `OkHttpClient` timeouts are configured to `connect=15s`, `write=30s`, `read=75s`, `call=90s` to handle normal cold starts without hanging indefinitely, and the UI surfaces retryable timeout messages if a cold start exceeds the window.
- **Monthly Instance Hours**: Render's free tier includes **750 free instance hours per month** across free web services; exceeding monthly allowances or upgrading for always-on availability incurs Render hosting charges.
- **Ephemeral Local Filesystem**: Free web services have **no persistent disk**. Any local filesystem writes are lost on restart, redeploy, or spin-down. The Suiter backend intentionally writes nothing to disk and holds no durable state.

---

## 7. Cost Separation (Render vs. Google Gemini API)

Render hosting costs and Google Gemini API usage costs are **completely separate** billing relationships:

1. **Render Hosting Costs**: Cover container runtime hours, bandwidth, and always-on/upgraded instance tiers if you move beyond the Free plan (`750` hours/month, `512 MB` RAM, `15`-minute spin-down).
2. **Google Gemini API Costs**: Cover token and multimodal image input/output usage billed by Google AI / Google Cloud under your `GEMINI_API_KEY` project. Neither Render hosting nor Gemini API usage is guaranteed to remain free for production traffic or above provider quota limits.

---

## 8. Data Flow, Privacy & Logging Statement

### What Data Is Sent to the Backend and Gemini
- **Profile Audit (`POST /v1/profile/analyze`)**: User's current bio text (`0..1500` chars), target platform (`HINGE`, `TINDER`, etc.), optional dossier fields from local `SharedPreferences` (`age`, `genderIdentity`, `raceOrHeritage`, `jobTitle`, `hobbies`, `socialFun`, `favoriteFood`, `datingGoals`, `datingVibe`), photo slot metadata (`index`, `detectedAspect`, `isEdited`, `editBadges`), and—only for user-selected local `content://` / `file://` photos—downscaled JPEG bytes (`<= 1024px`, EXIF/GPS metadata stripped by `Bitmap` re-encoding). Remote gallery URLs or raw `content://` URI strings are never forwarded to the backend or Gemini.
- **Bio Rewrites (`POST /v1/bio/rewrites`) & Hinge Prompts (`POST /v1/hinge-prompts`)**: Current bio text, target platform (for rewrites), and optional dossier context.
- **Dating Copilot (`POST /v1/copilot/replies`)**: Match context text entered by the user, reply/opener mode flag, and selected tone. Requests matching `SafetyGuardrail` prohibited categories are rejected locally on the backend before calling Gemini.

### Storage & Logging Guarantees
- **Zero Persistent Profile or Photo Storage**: The backend has no database, no Redis, and no disk storage. Uploaded photos exist only in `ByteArray` memory during the single `POST /v1/profile/analyze` request and are discarded immediately after returning the response.
- **Zero Sensitive Server Logging**: `CallLogging` (`Application.kt`) logs **only** `requestId`, HTTP `method`, `path`, `status`, and `durationMs`. It never logs request bodies, bios, dossier fields, match contexts, uploaded photos, `Authorization` headers, `x-goog-api-key`, or Gemini response payloads.
- **Client Logging**: `SuiterRemoteDataSource` sets OkHttp `HttpLoggingInterceptor` to `Level.NONE` in `release` builds and `Level.BASIC` (request line and status only, never bodies or headers) in `debug` builds.

---

## 9. Known Limitations, Audit Notes & Remaining Production Hardening

1. **No Firebase Auth or App Check Active Yet (Preserved Local Flow)**:
   - `app/google-services.json` is not present in the repository, and `firebase-auth` / `firebase-firestore` dependencies remain commented out in `app/build.gradle.kts`.
   - Per project requirements, the local unauthenticated flow is preserved (`AUTH_MODE=none` by default).
   - `AUTH_MODE=shared_token` is **only** a coarse staging guard—any shared token embedded in a mobile client binary can be extracted and cannot substitute for per-user authentication.
   - **Before public production launch**, enable real **Firebase Auth** and **Firebase App Check** (Play Integrity) in the Android app and verify Firebase ID / App Check tokens server-side on `/v1/*` routes.
2. **In-Memory Single-Instance Rate Limiting**:
   - `RateLimiter` tracks per-IP minute and daily counters in a bounded in-memory `ConcurrentHashMap` (max `10,000` buckets). Counters reset whenever the Render container restarts or spins down, and are not shared across multiple horizontal instances.
   - For multi-instance production scaling or strict per-user quotas, add a shared store (e.g., managed Redis) keyed by verified user ID.
3. **Production Monitoring & Alerting**:
   - Add external uptime checks on `GET /health`, log aggregation/error-rate alerts (filtering by `status=5xx`, `503 PROVIDER_QUOTA_EXCEEDED`, `429 RATE_LIMITED`), and Google Cloud / Gemini billing budget alerts before public release.
4. **Pre-Existing Committed Credential Audit Flag**:
   - A pre-existing `REVENUECAT_API_KEY` test fallback token is committed in root `.env.example` and `app/src/main/java/com/example/data/service/RevenueCatService.kt` (retained untouched so existing billing/unit test behavior is preserved). Replace it via untracked local `.env` / CI secrets before publishing a production Play Store build.
