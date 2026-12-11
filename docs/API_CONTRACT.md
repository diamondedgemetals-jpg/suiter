# Suiter Backend API Contract (`v1`)

This document defines the versioned HTTP JSON API exposed by the Kotlin/Ktor backend under `backend/` and consumed by the Suiter Android application (`app/src/main/java/com/example/data/remote/`).

---

## 1. General Conventions

- **Base URL**:
  - **Debug Android builds**: defaults to `http://10.0.2.2:8080/` (Android emulator loopback to host `localhost:8080`) unless overridden via `SUITER_BACKEND_URL`.
  - **Release Android builds**: requires an `https://` URL configured at build time via `SUITER_BACKEND_URL` (cleartext HTTP is blocked).
- **Response Content-Type**: All endpoints return `Content-Type: application/json; charset=utf-8`.
- **Standard Response Headers**:
  - `X-Request-Id`: Server-generated UUID identifying the request.
  - `X-Content-Type-Options: nosniff`
  - `Cache-Control: no-store`
  - `Retry-After`: Included on `429 RATE_LIMITED` responses (integer seconds until retry).
- **Authentication**:
  - `GET /health` is always unauthenticated.
  - All `/v1/*` routes support `AUTH_MODE`:
    - `none` (default for pre-production local flow): no `Authorization` header required.
    - `shared_token`: requires `Authorization: Bearer <API_SHARED_TOKEN>` (validated using constant-time byte comparison). Missing or invalid tokens return `401 UNAUTHORIZED`.

---

## 2. Size Limits, Timeouts & Retry Policy

### 2.1 Request Size Limits (Enforced via Streaming Byte Caps)

The backend reads request bodies and multipart parts through bounded `ByteReadChannel` streams and aborts immediately with `413 PAYLOAD_TOO_LARGE` before buffering oversized payloads into memory:

| Scope | Limit |
|---|---|
| JSON text endpoints (`/v1/bio/rewrites`, `/v1/hinge-prompts`, `/v1/copilot/replies`) | Max `65,536` bytes (`64 KB`) |
| `POST /v1/profile/analyze` `metadata` part | Max `65,536` bytes (`64 KB`) |
| `POST /v1/profile/analyze` `photos` parts | `0` to `6` parts, max `2,097,152` bytes (`2 MB`) per image |
| `POST /v1/profile/analyze` total `multipart/form-data` payload | Max `10,485,760` bytes (`10 MB`) |

### 2.2 Timeout & Retry Limits

| Hop | Timeout & Retry Behavior |
|---|---|
| **Backend -> Google Gemini REST API** | Connect timeout: `10s`.<br>Request/socket timeout: `min(GEMINI_TIMEOUT_MS, 25s)` for text routes; `GEMINI_TIMEOUT_MS` (default `35s`, clamped `1s..120s`) for multimodal `/v1/profile/analyze`.<br>Retries: max `1` retry on TCP connect failure (`ConnectTimeoutException` / `ConnectException`), plus max `1` retry on upstream HTTP `502`/`503` for **text** routes only. **0** upstream `502`/`503` retries for multimodal `/v1/profile/analyze`, and **0** retries on `400`/`401`/`403`/`429` or `RESOURCE_EXHAUSTED`. |
| **Android `OkHttpClient` -> Backend** | Connect: `15s`, Write: `30s`, Read: `75s`, Call: `90s` (accommodates Render free-tier cold starts and upstream AI latency without hanging indefinitely). |

---

## 3. Common Error Envelope & Error Codes

All non-2xx responses return a stable JSON error envelope containing **zero stack traces, zero upstream Gemini payloads, and zero secrets**:

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "currentBio must be at most 1500 characters.",
    "requestId": "6f7b9e6c-3b8b-4a34-9c4f-2c19b4a8c112",
    "retryable": false
  }
}
```

| HTTP Status | `error.code` | `retryable` | When Returned |
|---|---|---|---|
| `400` | `VALIDATION_ERROR` | `false` | Empty/malformed JSON, unknown `platform`, out-of-range `age` (`<18` or `>100`), oversized string fields, `photoSlots` empty/`>6`/non-sequential, `photos` count mismatch with `hasImageAttachment=true`, missing `metadata` part, or missing context on bio/prompt routes |
| `401` | `UNAUTHORIZED` | `false` | `AUTH_MODE=shared_token` is enabled and `Authorization: Bearer ...` header is missing or invalid |
| `404` | `NOT_FOUND` | `false` | Requested endpoint does not exist |
| `405` | `METHOD_NOT_ALLOWED` | `false` | HTTP method is not supported for the target route |
| `413` | `PAYLOAD_TOO_LARGE` | `false` | Request or multipart part exceeds `64 KB` (JSON/`metadata`), `2 MB` (single photo), or `10 MB` (total multipart) |
| `415` | `UNSUPPORTED_MEDIA_TYPE` | `false` | Non-`application/json` on JSON routes, non-`multipart/form-data` on `/v1/profile/analyze`, or image `Content-Type` / leading magic bytes not in `{image/jpeg, image/png, image/webp}` |
| `429` | `RATE_LIMITED` | `true` | Client IP exceeded per-minute (`RATE_LIMIT_PER_MINUTE`) or daily (`RATE_LIMIT_DAILY_MAX`) limit; includes `Retry-After` header |
| `502` | `PROVIDER_BAD_RESPONSE` | `true` | Upstream Gemini returned malformed JSON, missing fields, or schema violations |
| `503` | `PROVIDER_UNAVAILABLE` | `true` | `GEMINI_API_KEY` missing on server, upstream timeout/network failure, or Gemini `4xx`/`5xx` |
| `503` | `PROVIDER_QUOTA_EXCEEDED` | `true` | Upstream Gemini returned HTTP `429` or `RESOURCE_EXHAUSTED` |
| `500` | `INTERNAL_ERROR` | `false` | Unhandled server exception (returns generic sanitized message only) |

---

## 4. Shared Request Types

### 4.1 `platform` Enum (`DatingPlatformDto`)

Allowed exact uppercase values (matching Android `DatingPlatform.name`):

- `HINGE`, `TINDER`, `BUMBLE`, `GRINDR`, `SCRUFF`, `HER`, `FEELD`, `ALL`

If omitted or blank, defaults to `ALL`. Any other non-blank value returns `400 VALIDATION_ERROR`.

### 4.2 `BiographyContextDto`

Optional user dossier context (never persisted on the server; omitted or `null` when empty):

| Field | Type | Constraints |
|---|---|---|
| `age` | `Int?` | `18..100` (values `< 18` or `> 100` rejected with `400 VALIDATION_ERROR`) |
| `genderIdentity` | `String?` | Max `60` characters |
| `raceOrHeritage` | `String?` | Max `80` characters |
| `jobTitle` | `String?` | Max `100` characters |
| `hobbies` | `String?` | Max `250` characters |
| `socialFun` | `String?` | Max `250` characters |
| `favoriteFood` | `String?` | Max `120` characters |
| `datingGoals` | `String?` | Max `200` characters |
| `datingVibe` | `String?` | Max `80` characters |

---

## 5. Endpoints

### 5.1 `GET /health`

Readiness/liveness probe for Render health checks and local verification. Returns a minimal status payload without configuration values, secrets, model names, or internal diagnostics.

**Response `200 OK`**:
```json
{
  "status": "ok",
  "service": "suiter-backend",
  "version": "v1"
}
```

---

### 5.2 `POST /v1/profile/analyze`

Evaluates `1..6` profile photo slots alongside the user's bio, target dating platform, and optional dossier context.

**Request (`Content-Type: multipart/form-data`)**:

1. **`metadata`** (required part, `Content-Type: application/json`, max `64 KB`):
   - `platform`: `String` (optional, default `"ALL"`, must be a valid `DatingPlatformDto` name).
   - `currentBio`: `String` (optional, default `""`, max `1500` chars).
   - `biography`: `BiographyContextDto?` (optional).
   - `photoSlots`: `List<PhotoSlotMetadataDto>` (required, `1..6` items):
     - `index`: `Int` (must be sequential `0 .. photoSlots.size - 1`).
     - `detectedAspect`: `String` (optional, default `"Portrait"`, max `32` chars).
     - `isEdited`: `Boolean` (optional, default `false`).
     - `editBadges`: `List<String>` (optional, `0..10` items, each max `60` chars).
     - `hasImageAttachment`: `Boolean` (`true` if a corresponding binary part is attached in `photos`).

2. **`photos`** (`0..6` binary file parts, max `2 MB` each, max `10 MB` total multipart body):
   - Allowed declared `Content-Type`: `image/jpeg`, `image/jpg`, `image/png`, `image/webp`.
   - The server validates **leading magic bytes** on every uploaded file (`FF D8 FF` for JPEG, `89 50 4E 47 0D 0A 1A 0A` for PNG, `RIFF....WEBP` for WebP), rejecting mismatched or invalid binaries with `415 UNSUPPORTED_MEDIA_TYPE`.
   - The count of uploaded `photos` parts must match the exact count of `photoSlots` where `hasImageAttachment == true` (mapped 1:1 in order).
   - **Android Client Behavior**: `PhotoAttachmentHelper` only reads local `content://` or `file://` URIs via `ContentResolver`, downscales to max `1024px` longest side, and re-encodes as JPEG (quality `82`, stepping down to `70`/`58`/`45` if needed to stay `<= 2 MB`, naturally stripping EXIF/GPS metadata), capped at `9 MB` total. Remote `https://` URIs (e.g., emulator Test Gallery) and raw `content://` URI strings are **never** sent as URLs to the server; instead `hasImageAttachment` is `false`.
   - **Honest Fallback**: When `0` `photos` parts are attached (`hasImageAttachment == false` for all slots), the backend coaches strictly from bio, dossier, and slot metadata, sets `visualAnalysisPerformed = false`, and includes a clear notice in `limitations`. If only some slots include image bytes, `visualAnalysisPerformed = true` and `limitations` notes which slots were evaluated from metadata only.

**Example `metadata` JSON part**:
```json
{
  "platform": "HINGE",
  "currentBio": "Coffee snob, weekend trail runner, and amateur pasta maker.",
  "biography": {
    "age": 29,
    "genderIdentity": "Man",
    "jobTitle": "Product Designer",
    "hobbies": "Trail running, cooking",
    "favoriteFood": "Fresh pasta",
    "datingGoals": "Long-term relationship",
    "datingVibe": "Flirtatious, and funny"
  },
  "photoSlots": [
    {
      "index": 0,
      "detectedAspect": "Portrait",
      "isEdited": true,
      "editBadges": ["Warm Glow +40%", "Eye Clarity +50%"],
      "hasImageAttachment": true
    }
  ]
}
```

**Response `200 OK` (`ProfileAnalyzeResponseDto`)**:
```json
{
  "overallScore": 76,
  "photoQualityScore": 78,
  "diversityScore": 65,
  "bioHookScore": 81,
  "firstImpressionScore": 77,
  "leadPhotoIndex": 0,
  "recommendedOrder": [0],
  "summaryTitle": "Strong Lead Potential • Add Lifestyle & Group Variety",
  "topStrength": "Warm outdoor lighting and specific food/hobby hooks in your bio invite easy openers.",
  "topFix": "Add full-body and social-proof shots to boost diversity beyond a single portrait.",
  "freeInsight": "Keep your natural smile in slot #1 and pair it with an action shot from a weekend trail run.",
  "premiumLockedCount": 4,
  "visualAnalysisPerformed": true,
  "limitations": [],
  "detailedPhotoAudits": [
    {
      "photoIndex": 0,
      "label": "Photo #1 • Lead Portrait",
      "isLeadPick": true,
      "ratingScore": 78,
      "honestCritique": "Clear eye contact and flattering warm daylight; slightly tight crop cuts off shoulders.",
      "strengths": ["Natural smile", "Even daylight exposure"],
      "flags": ["Frame slightly wider for stronger posture context"],
      "actionTip": "Use a chest-up framing at golden hour to maximize first-glance warmth."
    }
  ]
}
```

**Response Invariants (Enforced Server-Side)**:
- `overallScore`, `photoQualityScore`, `diversityScore`, `bioHookScore`, `firstImpressionScore`, and each `ratingScore` are clamped to `0..100`.
- `leadPhotoIndex` is clamped to `0 .. photoSlots.size - 1`.
- `recommendedOrder` is normalized to a complete permutation of `0 .. photoSlots.size - 1`.
- `detailedPhotoAudits.size == photoSlots.size` with sequential `photoIndex` values and `isLeadPick == (photoIndex == leadPhotoIndex)`.
- `premiumLockedCount` is clamped to `0..10` (default `4`).
- `visualAnalysisPerformed` is `false` whenever `attachedPhotos.isEmpty()`.

---

### 5.3 `POST /v1/bio/rewrites`

Generates `4` to `5` platform-tailored dating profile bio rewrites.

**Request (`Content-Type: application/json`, max `64 KB`)**:
- `originalBio`: `String` (optional, default `""`, max `1500` chars).
- `platform`: `String` (optional, default `"ALL"`, valid `DatingPlatformDto` name).
- `biography`: `BiographyContextDto?` (optional).
- **Validation**: At least one of `originalBio.trim()` or a non-blank meaningful `biography` field (`jobTitle`, `hobbies`, `socialFun`, `favoriteFood`, `datingGoals`) must be present, otherwise returns `400 VALIDATION_ERROR`.

**Example Request**:
```json
{
  "originalBio": "Software engineer who loves bouldering and tacos.",
  "platform": "HINGE",
  "biography": {
    "age": 30,
    "jobTitle": "Software Engineer",
    "hobbies": "Bouldering, specialty coffee",
    "favoriteFood": "Al pastor tacos",
    "datingVibe": "Flirtatious, and funny"
  }
}
```

**Response `200 OK` (`BioRewritesResponseDto`)**:
Returns up to `5` `BioRewriteDto` items (`id`, `tone`, `targetApp`, `bioText`, `whyItWorks`):
```json
{
  "rewrites": [
    {
      "id": "bio-1",
      "tone": "Flirtatious, and funny",
      "targetApp": "Hinge",
      "bioText": "Software engineer by day, relentless al pastor taco critic by night. Bonus points if you can keep up on a Saturday morning bouldering session.",
      "whyItWorks": "Combines career stability with playful food banter for an easy first message."
    }
  ]
}
```

---

### 5.4 `POST /v1/hinge-prompts`

Generates `3` to `4` conversational Hinge prompt question-and-answer pairs.

**Request (`Content-Type: application/json`, max `64 KB`)**:
- `bioText`: `String` (optional, default `""`, max `1500` chars).
- `biography`: `BiographyContextDto?` (optional).
- **Validation**: At least one of `bioText.trim()` or a non-blank meaningful `biography` field (`jobTitle`, `hobbies`, `socialFun`, `favoriteFood`, `datingGoals`) must be present, otherwise returns `400 VALIDATION_ERROR`.

**Example Request**:
```json
{
  "bioText": "Weekend baker and trail runner looking for someone to share spicy ramen with.",
  "biography": {
    "hobbies": "Baking sourdough, trail running",
    "favoriteFood": "Spicy miso ramen"
  }
}
```

**Response `200 OK` (`HingePromptsResponseDto`)**:
Returns up to `4` `HingePromptDto` items (`promptQuestion`, `promptAnswer`, `category`):
```json
{
  "prompts": [
    {
      "promptQuestion": "Together, we could...",
      "promptAnswer": "Rank the city's best spicy miso ramen after earning it on a morning trail run.",
      "category": "Instant First Date Concept"
    }
  ]
}
```

---

### 5.5 `POST /v1/copilot/replies`

Generates `3` to `4` match openers or conversation replies tailored to an optional tone.

**Request (`Content-Type: application/json`, max `64 KB`)**:
- `matchContext`: `String` (required, trimmed length `1..1500` chars).
- `isReplyMode`: `Boolean` (optional, default `false`; `false` = Match Openers, `true` = What to Say Next).
- `tone`: `String?` (optional, max `60` chars; defaults to `"Flirtatious, and funny"` in AI prompt when omitted/blank).

**Example Request**:
```json
{
  "matchContext": "They posted a photo holding a fresh sourdough loaf and said 'Best crust in town'.",
  "isReplyMode": false,
  "tone": "Flirtatious, and funny"
}
```

**Response `200 OK` (`CopilotRepliesResponseDto`)**:
```json
{
  "replies": [
    {
      "id": "reply-1",
      "style": "Flirtatious, and Funny Opener",
      "text": "Bold claim on best crust in town—are we talking bakery-level talent or a very photogenic happy accident?",
      "reason": "Playful curiosity invites them to defend their baking skills and starts effortless banter."
    }
  ]
}
```

**Safety Guardrail Behavior**:
Before calling Gemini, `SafetyGuardrail` screens `matchContext` for prohibited categories (sexually explicit content/NSFW, minors/underage, harassment, stalking, threats, revenge, weapons, blackmail/extortion, illegal activity). When triggered, the backend **does not call Gemini** and returns `200 OK` with a single refusal item whose `id` is `"refusal"` (matched by `CopilotScreen.kt` to render a safety policy refusal card):

```json
{
  "replies": [
    {
      "id": "refusal",
      "style": "Safety Policy Guardrail",
      "text": "Suiter cannot generate responses involving sexually explicit content, minors, harassment, stalking, threats, or illegal activity. We encourage respectful, consensual, and engaging conversations.",
      "reason": "Content flagged under Safety and user content policies."
    }
  ]
}
```

Non-refusal AI responses never emit `id: "refusal"` (any accidental `"refusal"` ID from the model is normalized to `"reply-<n>"`).
