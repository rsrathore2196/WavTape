# WavTape Ai beta

WavTape Ai is available in debug builds. The default public release keeps it disabled. Use `-PwavtapeAiBeta=true` only for eligible internal releases. Confirm the intended audience and regions against [Google’s Gemini API terms](https://ai.google.dev/gemini-api/docs/terms) before distribution.

Open **Configure WavTape Ai** in Accounts & Connections, connect your Google AI Studio key, and choose a voice. Install the optional speech packs for Kokoro voices and Whisper recognition where Android’s on-device recognizer is unavailable. The Home assistant button appears after the connection succeeds and the switch is on. Select **WavTape Ai** in Recommendation Provider to enable AI shelves and automatic queue suggestions.

The app requests `gemini-2.5-flash` and validates the key with a one-token request. Google documents that the alias routes to `gemini-3.5-flash-lite` effective December 1, 2026. For projects that receive HTTP 404 on the old model before that date, the app retries against the documented successor. Availability and free quota depend on the user’s project. [Model lifecycle](https://ai.google.dev/gemini-api/docs/models/gemini-2.5-flash)

The key stays in Keystore-backed storage excluded from backups. Speech recognition and synthesis run locally. Gemini receives verified public recording metadata, limited public-topic questions, and coarse taste and mood categories. Profile names are inserted into replies on the device. Raw audio, transcripts, listening history, and account details stay local. Public-topic chat keeps up to four turns in memory. The integration uses the WavTape sparkle mark. Google’s product icon can replace the drawable once its use has been approved. [Google product icon guidance](https://about.google/brand-resource-center/brand-elements/#product-icons)

## Verification on Android

- Use an eligible key and try “Play On Top by Karan Aujla”, “I’m feeling sad, play something nice”, “Play some jazz”, “Shuffle the queue”, and “Queue One by Artist A, then Two by Artist B”, using actual catalogue titles for both queued songs.
- Ask about a supported public topic such as “What is the capital of Australia?” and then “Tell me more”. Check that the assistant remembers the topic while the popup remains open.
- Test denial and granting of the mic permission, live intermediate captions, both voices, and leaving the popup while listening or speaking. Confirm the voice or microphone level drives the orb. Check transient music ducking and volume restoration on the device’s audio route. Bit-perfect playback keeps its output settings and can show captions without speaking over the music.
- Select the AI provider. Check the generated themed shelves, Infinite Radio, and autoplay refill. Verify the five-hour Home cache, automatic provider fallback on disablement, and native recommendations on a network or quota failure.

## Speech components

The beta uses [sherpa-onnx v1.12.40](https://github.com/k2-fsa/sherpa-onnx/tree/v1.12.40) (Apache-2.0) with dependencies including [eSpeak NG](https://github.com/espeak-ng/espeak-ng) (GPL-3.0). Optional packs use [Whisper](https://github.com/openai/whisper) (MIT) and [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) (Apache-2.0). The build pins the native runtime checksum. The app verifies archive size and SHA-256 before extraction. Keep notices and corresponding source available when distributing these binaries.
