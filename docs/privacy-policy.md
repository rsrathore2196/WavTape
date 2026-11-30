# WavTape Privacy Policy

Effective November 30, 2026.

## Information stored on your device

WavTape stores the profile and preferences you set, your library, listening history and stats, selected lyrics and offsets, downloads, and cache files. If you connect an account or add an AI key, WavTape stores the necessary credentials and session data in encrypted storage. Saved connection credentials are excluded from Android backups and WavTape backup exports. A library or settings backup you create can contain listening activity and other preferences. You control where that file is saved and who receives it.

## Audio and WavTape Ai

If you enable **Hey WavTape** and grant microphone permission, the app checks short audio frames for the English wake phrase while WavTape is in the foreground. It continues listening for the phrase during playback and uses Android echo cancellation when supported by the recording route. Wake audio is processed in memory on your device and is discarded. The wake phrase itself does not make a Gemini request. The wake detector releases the microphone when the assistant opens, when you switch away from the app, or when you turn detection off.

The Volume Down shortcut uses Android key events. It does not monitor the microphone. Opening WavTape Ai by button, voice or shortcut enables the normal assistant dialog. You can type requests if you choose not to grant microphone permission. Speech recognition and synthesis run on the device, using Android’s on-device speech services or the optional offline packs. The app does not store recordings of your voice or send microphone audio to Gemini.

Your Google AI Studio key is sent to Google to authenticate requests. Gemini can receive limited structured music requests, public catalogue information, sanitized public-topic conversation, interface language, music region, and coarse genre, mood and language preferences. WavTape does not send your raw speech transcript, profile name, individual listening history or stats, app setting commands, add-on URLs, or other account credentials to Gemini. Local stats and settings requests run on your device. Google processes API requests under the terms for your project and region. [Gemini API terms](https://ai.google.dev/gemini-api/docs/terms) · [Google Privacy Policy](https://policies.google.com/privacy)

## Other network services

Search, streaming, artwork, and lyric features contact their respective providers and can send track or search metadata. Requests reveal normal network information such as your IP address to the service or proxy receiving them. Connected libraries use provider sessions for account-specific requests. WavTape sends eligible listening activity to Last.fm when scrobbling is enabled and can sync qualified plays to YouTube Music if you enable that option. App update checks and optional speech-pack downloads can contact GitHub. [GitHub Privacy Statement](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement)

## Your controls

In **Accounts & Connections**, turn off a trigger, turn off WavTape Ai, remove your saved API key, or disconnect a linked account. You can revoke microphone access in Android settings and manage downloads, cache and exported backup files. Clearing WavTape’s app data removes its local records and saved connections. To revoke a Gemini key or remove activity already sent to a provider, use the controls offered by that provider. Questions can be raised through the project’s support links. [WavTape project](https://github.com/rsrathore2196/WavTape)
