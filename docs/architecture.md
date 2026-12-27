# WavTape architecture overview

This document describes the main source-code areas in the current repository. It is a navigation guide rather than a strict dependency diagram; implementation details can evolve as the app changes.

## Project layout

The repository contains two Gradle modules:

- app — the Android application.
- benchmark — performance benchmarking support.

The main application code is under app/src/main/java/com/example.

| Package | Responsibility |
| --- | --- |
| ui | Jetpack Compose screens, reusable components, themes, navigation UI, and ViewModels. |
| data | Local data, models, remote data sources, caching, importers, and repositories. |
| playback | Playback policy, audio quality, output routing, equalizer and DSP, crossfade, DAC handling, and DSD-related logic. |
| service | Background music service, MediaSession integration, local playback, streaming data sources, and audio caching. |
| connections | Connected account state and integrations such as YouTube and Last.fm, plus Spotify-related recommendation support. |
| assistant | Gemini client, model discovery and compatibility policy, AI recommendations, lyrics translation, and AI Pulse. |
| recommendation | Home recommendation policy, personal recommendations, Mood Radio, and related discovery coordination. |
| jam | WavTape Jam API, room/session state, WebSocket communication, playback coordination, and track resolution. |
| performance | Performance settings and background-work coordination. |
| config | App-level configuration. |
| downloads | Download-related application logic. |
| search | Search-related application logic. |
| updater | Update-related application logic. |
| util | Shared utility code. |

Native audio code and its CMake build configuration live under app/src/main/cpp.

## Main technology choices

- **Kotlin** is the primary application language.
- **Jetpack Compose** and **Material 3** provide the UI.
- **AndroidX Media3 / ExoPlayer** and Android's media-session APIs support playback and system media controls.
- **Room** and **DataStore** support local persistence and preferences.
- **OkHttp**, **Retrofit**, and **Ktor** support network communication.
- **Coil** handles image loading.
- **C++**, the Android NDK, and CMake are used for native audio components.

Exact dependency versions are maintained in [gradle/libs.versions.toml](../gradle/libs.versions.toml), and Android build settings are maintained in [app/build.gradle.kts](../app/build.gradle.kts).

## How to navigate a change

- **UI behavior:** Start with ui/screens, ui/components, ui/viewmodel, and ui/theme. Trace the ViewModel and repository calls before changing presentation.
- **Music data or library:** Inspect the relevant data/local, data/remote, and data/repository code.
- **Playback or audio output:** Trace the playback policy and the service integration together. A UI control may affect a long-lived player or Android MediaSession.
- **AI behavior:** Inspect assistant and its policy/configuration documentation. Do not assume every discovered Gemini model has free-tier eligibility.
- **Jam behavior:** Inspect jam together with the normal playback service and session controls. Jam should coordinate the existing playback experience rather than create an unrelated player.
- **Connected services:** Inspect connections and the provider-specific authentication/session handling.

## Build and test

Use the repository's [Build from source](../README.md#build-from-source) instructions. Run focused unit tests and lint for the code being changed. Device-dependent behavior—especially DAC output, Bluetooth, network discovery, and synchronized playback—needs appropriate manual/device validation in addition to automated tests.

For contribution expectations, see [CONTRIBUTING.md](../CONTRIBUTING.md).
