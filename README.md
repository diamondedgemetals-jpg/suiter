# Suiter — Android Dating Profile Optimizer & Ktor AI Backend

Suiter is an Android dating profile coach (Jetpack Compose) backed by an independently buildable Kotlin/Ktor web service (`backend/`) that proxies AI coaching requests to the Google Gemini REST API.

> **Security Principle**: Never place `GEMINI_API_KEY` or server tokens in root `.env`, `BuildConfig`, or the Android APK. All AI provider credentials reside exclusively on the backend server at runtime.

---

## Architecture Overview

- **Android App (`app/`)**:
  - Preserves local-first user dossier storage (`SharedPreferences`), onboarding, photo selection/editing, synchronous dating-app recommendations (`recommendDatingSite`), and RevenueCat billing.
  - Requires `minSdk = 26` and integrates **ML Kit GenAI Prompt API** (`com.google.mlkit:genai-prompt:1.0.0-beta4` via `OnDeviceCoachPromptService`) for optional on-device Gemini Nano confidence tips when `FeatureStatus.AVAILABLE`.
  - Free plan allows up to **3 photos**, **1 free studio image edit**, and limited coaching; full 6-photo lineups, unlimited edits, and full Dating Counselor guidance unlock when an active paid subscription or 30-day Boost top-up is active (with simulated billing fallbacks restricted to `DEBUG` builds).
  - Previews 20+ Google Play dating sites during onboarding/setup and activates one-click Play Store links once profile setup completes.
  - Communicates over Retrofit (`2.12.0`) + Moshi (`1.15.2`) + OkHttp (`4.10.0`) via `SuiterRemoteDataSource` and `GeminiOptimizerService`.
  - Compresses and strips EXIF/GPS metadata from user-selected local photos (`content://` / `file://`) via `PhotoAttachmentHelper` before multipart upload; if image bytes are unavailable (e.g., remote gallery URLs), the backend reports `visualAnalysisPerformed = false` with explicit `limitations` notices in `ScoreRevealScreen`.
- **Kotlin/Ktor Backend (`backend/`)**:
  - Standalone Gradle JVM (`21`) + Ktor (`3.1.2`) Netty service (`suiter-backend`) excluded from root `settings.gradle.kts`.
  - Binds to `0.0.0.0:$PORT`, enforces streaming payload size limits, magic-byte image validation, per-IP rate limiting, Copilot safety guardrails, and zero sensitive logging or disk persistence.
  - Packaged with a multi-stage `backend/Dockerfile` and root `render.yaml` for Render Web Service deployment over HTTPS.

---

## Documentation

- **[API Contract (`docs/API_CONTRACT.md`)](docs/API_CONTRACT.md)**: Versioned `v1` endpoints (`GET /health`, `POST /v1/profile/analyze`, `POST /v1/bio/rewrites`, `POST /v1/hinge-prompts`, `POST /v1/copilot/replies`), DTO schemas, size/timeout limits, safety guardrail behavior, and stable error codes.
- **[Backend Deployment & Operations (`docs/BACKEND_DEPLOYMENT.md`)](docs/BACKEND_DEPLOYMENT.md)**: Local startup, exact manual Render Dashboard setup steps, environment variable names, Android `SUITER_BACKEND_URL` configuration, Render free-tier caveats, cost separation, data flow/privacy, and remaining production Auth/App Check hardening.

---

## Quick Start

### 1. Run the Backend Locally

1. Inspect `backend/.env.example` for supported environment variables (`PORT`, `GEMINI_API_KEY`, `GEMINI_MODEL`, `GEMINI_TIMEOUT_MS`, `RATE_LIMIT_PER_MINUTE`, `RATE_LIMIT_DAILY_MAX`, `TRUST_PROXY_HEADERS`, `AUTH_MODE`, `API_SHARED_TOKEN`).
2. Set `GEMINI_API_KEY` in your local shell environment (do **not** put `GEMINI_API_KEY` in the root Android `.env` file) and run the backend:

   ```bash
   # macOS / Linux
   export PORT=8080
   export GEMINI_API_KEY="<your-gemini-api-key>"
   gradle -p backend run --no-daemon
   ```

   ```powershell
   # Windows PowerShell (with Gradle 9.3.1 + JDK 21)
   $env:PORT = "8080"
   $env:GEMINI_API_KEY = "<your-gemini-api-key>"
   & "<path-to-gradle>\gradle.bat" -p backend run --no-daemon `
     "-Dorg.gradle.java.home=C:\Program Files\Microsoft\jdk-21.0.12.8-hotspot" `
     "-Dorg.gradle.java.installations.auto-download=false"
   ```

3. Verify the health endpoint:

   ```bash
   curl -i http://localhost:8080/health
   # {"status":"ok","service":"suiter-backend","version":"v1"}
   ```

4. Run backend tests:

   ```bash
   gradle -p backend test --no-daemon
   ```

### 2. Build & Run the Android App

- **Debug builds** default `SUITER_BACKEND_URL` to `http://10.0.2.2:8080/` (Android emulator loopback to your host machine's `localhost:8080`), with `app/src/debug/res/xml/network_security_config.xml` permitting cleartext HTTP only for loopback hosts (`10.0.2.2`, `localhost`, `127.0.0.1`).
- **Release builds** require an `https://` backend URL passed via Gradle property or environment variable:

  ```bash
  gradle assembleRelease -PSUITER_BACKEND_URL=https://<your-service-name>.onrender.com/
  ```

- Run Android unit tests and debug APK build:

  ```bash
  gradle testDebugUnitTest assembleDebug --no-daemon
  ```

> **Note**: Do not modify `signingConfigs` or `buildTypes.*.signingConfig` in `app/build.gradle.kts` unless explicitly updating release signing infrastructure.
