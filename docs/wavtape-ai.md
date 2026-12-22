# WavTape Ai

Open **Accounts & Connections → Configure WavTape Ai** and connect your own Google AI Studio API key. Turn on WavTape Ai and select it under **Recommendation Provider** to personalize Home shelves, radio, and autoplay. Actual access, limits, and billing depend on your Google project, account, region, and Google's current pricing. [Gemini API documentation](https://ai.google.dev/gemini-api/docs) · [Gemini API pricing](https://ai.google.dev/gemini-api/docs/pricing) · [Gemini API terms](https://ai.google.dev/gemini-api/docs/terms)

## Model Discovery & Selection

WavTape does **not** lock requests to a single static model sequence. Instead, it combines live discovery from Google's official `v1beta/models` endpoint (`models.list`, paginated up to 10 pages with `pageSize=1000`) with a verified compatibility policy:

- **Discovered models**: Any model returned by `models.list` for your key that advertises `generateContent`, passes token-limit checks (`inputTokenLimit >= 256`, `outputTokenLimit >= 64` when provided), and is not excluded as a non-text or modality-specialized model (such as embedding, image, audio/TTS/speech, video, music, live/realtime/bidi, or robotics models).
- **Policy-recommended (verified) models**: Models explicitly listed in [`docs/gemini-model-policy.json`](gemini-model-policy.json) with `freeTierTextInputOutput: true`, `structuredJson: true`, supported `tasks`, and supported `thinkingLevels`.
- **Fallback models**: Every remaining eligible model returned by discovery and allowed by the active selection mode and task.
- **Retired / paid-only / excluded models**: Models listed in `retiredModels` (e.g., `gemini-4-argon`), `paidOnlyModels` (e.g., `gemini-4-carbon`, `gemini-4-neon`, `gemini-omni-flash`), incompatible modality models, or models rejected at runtime for lacking structured JSON support.

Eligible candidates are ranked per `(credential, model)` using:

1. Model family (Gemini family ahead of generic text models).
2. Recent reliability (healthy/untested ahead of models with consecutive transient failures).
3. Task-matched speed/capability tier:
   - `VALIDATION`, `QUICK_RECOMMENDATION`, and `ADAPTIVE_SOUND` prefer `LIGHTWEIGHT` → `FAST` → `CAPABLE`.
   - `RECOMMENDATION` and `LYRICS` prefer `FAST` → `LIGHTWEIGHT` → `CAPABLE`.
   - `PULSE` prefers `CAPABLE` → `FAST` → `LIGHTWEIGHT` (and prioritizes models supporting `MEDIUM` thinking).
4. Observed latency (in-memory exponential moving average, bucketed in 250 ms bands).
5. Parsed model generation version (newer ahead of older), GA ahead of preview/experimental, policy-profiled tie-break, then alphabetical order.

## Free-Tier Eligibility & Billing Limitations

**Availability in `models.list` does not mean a model is free.** Google's `v1beta/models` endpoint does **not** expose per-model free-tier eligibility or project billing status.

- WavTape's default client selection mode is **`FREE_TIER_ONLY`** (`GeminiModelSelectionMode.FREE_TIER_ONLY`):
  - **Verified eligible**: Listed in the verified compatibility policy with `freeTierTextInputOutput: true` and not in `paidOnlyModels` or `retiredModels`.
  - **Ineligible**: Listed in `paidOnlyModels` or `retiredModels` (never selected).
  - **Unknown**: Any model not listed in the verified policy, or when eligibility metadata is unavailable. **Unknown models are never treated as free** and are never silently fallen back to in `FREE_TIER_ONLY` mode.
  - When no verified eligible model is available for a task, WavTape stops gracefully with an explicit model-eligibility error (`AiFailure.MODEL` / `AiErrorDetail.NO_ELIGIBLE_FREE_TIER_MODEL`) rather than falling back to an unverified or potentially paid model.
- **`UNRESTRICTED` mode** (`GeminiModelSelectionMode.UNRESTRICTED`) is an internal/programmatic mode (not exposed as a user toggle in the UI) that admits newly discovered compatible text models even when their free-tier eligibility is unknown. On a project with billing enabled, unrestricted requests can incur charges according to Google's pricing.
- WavTape cannot inspect your project's billing settings and cannot guarantee zero charges or unlimited usage. Use a Google AI Studio Free tier project without billing enabled if you want to avoid unexpected charges.

As verified against Google's official pricing documentation (December 2026), examples of models offering a Free tier include `gemini-4-hydrogen`, `gemini-3.8-flash`, `gemini-3.6-flash`, and `gemini-3.5-flash-lite`, while `gemini-4-carbon`, `gemini-4-neon`, and `gemini-omni-flash` are paid-only, and `gemini-4-argon` is deprecated. Google may change model pricing, limits, and availability at any time.

## Caching, Compatibility Policy & Offline Recovery

- **Model discovery cache**: Stored in memory per credential digest for **1 hour** (or **5 minutes** when empty). If a model returns `404` / unavailable, it is removed from the credential's cache immediately and put in cooldown (300 s). If all tried models are unavailable, the cache is invalidated.
- **Stale discovery recovery**: If `models.list` fails transiently or times out (5 s discovery budget), WavTape reuses the last cached discovered list for that credential when available. If no cached list exists, `FREE_TIER_ONLY` mode falls back only to non-retired, non-paid-only entries from the active verified policy (never to unverified model IDs).
- **Compatibility policy refresh**: WavTape fetches [`docs/gemini-model-policy.json`](gemini-model-policy.json) over HTTPS every 12 hours (15-minute backoff after failure, 2.5 s client timeout) with no API key or user data sent. Updates are rejected if their `revision` rolls back, schema is invalid, or a model appears in both `models` and `paidOnlyModels`. The last valid policy is saved atomically in private no-backup storage with a SHA-256 integrity digest.
- **Before first download / when stale**: Before any remote policy is saved, WavTape uses its shipped verified snapshot (`safeDefaults`). If a saved policy is older than 7 days and remote refresh fails, WavTape retains it in **advisory** mode (keeping previously verified entries, `paidOnlyModels`, and `retiredModels`) rather than disabling Gemini connectivity. If the policy provider itself throws unexpectedly or times out, `GeminiClient` falls back to an empty policy—which in `FREE_TIER_ONLY` mode treats models as `UNKNOWN` and refuses unverified fallback.

## Retries, Cooldowns, Quotas, Concurrency & Deadlines

- **Connection validation**: New or replaced keys are verified with a live `generateContent` request requiring `{"ok":true}` under a JSON schema. The connection card displays the actual `modelVersion` returned by Google (or the requested model alias when omitted).
- **Capability adaptation**: For models that explicitly report `thinking: false` (or reject `thinkingConfig`/`thinkingLevel` with HTTP 400), WavTape retries once without `thinkingConfig` and caches that limitation. If a model rejects `responseFormat`, WavTape retries once with `responseMimeType` + `responseSchema`. If a model rejects structured output entirely, it is cooled down and skipped on subsequent requests.
- **Thinking levels**: `VALIDATION`, `QUICK_RECOMMENDATION`, `RECOMMENDATION`, `ADAPTIVE_SOUND`, and `LYRICS` request `LOW` thinking; `PULSE` requests `MEDIUM`.
- **Bounded retries & fallback**:
  - Transient server errors (`500`, `502`, `503`, `504` without `Retry-After`) and recoverable transport failures (`SocketTimeoutException`, `SocketException`/`ConnectException`/`EOFException`, `UnknownHostException`) retry up to **1 time** per model with exponential backoff + jitter (200–350 ms) when the remaining deadline allows.
  - Exhausted transient server/timeout/reset failures cool down that model (15 s) and advance to the next eligible model. Exhausted DNS failures stop immediately (all models share Google's host).
  - Permanent failures—invalid API keys (`401`, `API_KEY_*`, leaked key), unsupported regions, non-model-scoped `403 PERMISSION_DENIED`, TLS (`SSLException`), blocked/invalid answers (`AiFailure.RESPONSE`), and plain `400` bad requests—stop immediately without retrying.
- **Quota & rate limits**:
  - WavTape honors Google's `Retry-After` header (seconds or HTTP-date), `google.rpc.RetryInfo.retryDelay`, and daily reset timing (midnight America/Los_Angeles for `PerDay` quotas).
  - **Model-scoped** `429` errors (every `QuotaFailure` violation names the requested model) cool down only that model and advance immediately to another eligible model.
  - **Project-wide or unclassified** `429` errors and service-wide `503` responses with `Retry-After` pause the credential and stop switching models. [Gemini rate limits](https://aistudio.google.com/docs/rate-limits)
- **Concurrency & deadlines**: A priority scheduler allows up to 2 concurrent Gemini requests while capping background work at 1, ensuring foreground user requests (`VALIDATION`, `QUICK_RECOMMENDATION`, `LYRICS`, `PULSE`, active Mood Radio start) always have reserved capacity and run ahead of background work (Home refresh, Mood starter warming, Adaptive Sound prefetch). Coroutine cancellation immediately cancels the active OkHttp call and never triggers retries or fallbacks. Each task enforces per-attempt and total deadlines (`VALIDATION` 12 s / 30 s, `QUICK_RECOMMENDATION` 9 s / 18 s, `RECOMMENDATION` 16 s / 34 s, `ADAPTIVE_SOUND` 12 s / 25 s, `LYRICS` 24 s / 48 s, `PULSE` 23 s / 47 s).

## Features & Privacy

WavTape checks suggested recordings against the music catalogue and uses its standard recommendations when AI suggestions are unavailable. Your key is kept in encrypted storage outside backups. Gemini receives only public catalogue information and limited music preferences needed for the features you use. Raw listening history stays on your device. [User Agreement](user-agreement.md) · [Privacy Policy](privacy-policy.md)

With WavTape Ai connected and enabled, these tools also work when a different recommendation provider is selected:

- **Lyrics translation** translates the lyrics you select into your chosen language while preserving timing. The standard translator handles requests when Gemini is unavailable or WavTape Ai is off.
- **WavTape AI Pulse** opens from the card below the period selector in Listening Stats whenever WavTape Ai is connected and enabled. Your Week in Sound, Sonic DNA, and Taste Evolution use on-device statistics and optional Gemini explanations. The four discovery modes verify suggested recordings against the music catalogue; Rediscover requires a known older favorite last heard at least 60 days ago.
- **WavTape Adaptive Sound** appears on the Equalizer page while WavTape Ai is connected and enabled. It combines a cached or Gemini-proposed strategy for public recordings with local measurements of decoded audio. Bit-Perfect pauses analysis and adjustment, and turning Adaptive Sound off restores saved manual settings.
