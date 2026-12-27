<div align="center">

  <a href="https://wavtape.pages.dev/">
    <img src="assets/branding/wavtape-logo.png" width="112" alt="WavTape app logo" />
  </a>

  <br />

  <a href="https://wavtape.pages.dev/">
    <img src="assets/branding/wavtape-wordmark.png" width="250" alt="WavTape" />
  </a>

  <h3>Redefining High Fidelity</h3>
  <p><strong>An open-source Android music experience.</strong></p>
  <p>Discover music, play your collection, shape your sound, and listen together. WavTape brings online music discovery, local audio, high-fidelity playback controls, intelligent features, and a polished Liquid Glass interface into one app.</p>

  <p>
    <a href="https://github.com/rsrathore2196/WavTape/releases/latest"><img src="https://img.shields.io/github/v/release/rsrathore2196/WavTape?style=for-the-badge&logo=github&label=Latest%20release&color=2563eb" alt="Latest release" /></a>
    <a href="https://github.com/rsrathore2196/WavTape/releases/latest"><img src="https://img.shields.io/badge/Download-Android%20APK-16865a?style=for-the-badge&logo=android&logoColor=white" alt="Download Android APK" /></a>
    <a href="https://github.com/rsrathore2196/WavTape"><img src="https://img.shields.io/github/stars/rsrathore2196/WavTape?style=for-the-badge&logo=github&color=242b37" alt="GitHub stars" /></a>
  </p>

  <p>
    <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat&logo=android&logoColor=white" alt="Android 7.0 and above" />
    <img src="https://img.shields.io/badge/Kotlin-2.4.20-7F52FF?style=flat&logo=kotlin&logoColor=white" alt="Kotlin" />
    <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose and Material 3" />
    <a href="LICENSE/GPL%203.0"><img src="https://img.shields.io/badge/License-GPL--3.0-315681?style=flat&logo=opensourceinitiative&logoColor=white" alt="GPL 3.0 license" /></a>
  </p>

  <p>
    <a href="https://wavtape.pages.dev/">Website</a> ·
    <a href="https://github.com/rsrathore2196/WavTape/releases">All releases</a> ·
    <a href="https://t.me/WavTapeOfficial">Updates & support</a> ·
    <a href="https://t.me/WavTapeDiscussion">Community</a>
  </p>

  <sub>Formerly known as Xtreme Player</sub>

</div>

---

## Contents

- [Overview](#overview)
- [Screenshots](#screenshots)
- [Features](#features)
- [WavTape AI](#wavtape-ai)
- [WavTape Jam](#wavtape-jam)
- [WavTape Connect](#wavtape-connect)
- [Download and install](#download-and-install)
- [Technology](#technology)
- [Build from source](#build-from-source)
- [Documentation and support](#documentation-and-support)
- [Contributing](#contributing)
- [Privacy, disclaimer, and license](#privacy-disclaimer-and-license)

## Overview

WavTape is a modern Android music player built for listeners who want more control over how they discover, organize, and experience music.

It brings online music discovery and playback together with a local music library, offline downloads for supported sources, detailed audio controls, synchronized lyrics, connected music services, and optional Gemini-powered tools. Its Material 3 foundation and Liquid Glass-inspired presentation bring those capabilities together in a carefully designed interface.

**What makes WavTape different**

- **Audio control:** Bit-Perfect mode, compatible USB DAC output, DSD playback options, audio diagnostics, and a configurable equalizer.
- **A complete listening experience:** Online discovery, local files, playlists, downloads, listening history, and synchronized lyrics.
- **Intelligent tools:** Optional AI recommendations, Mood Radio, AI Pulse, lyrics translation, and Adaptive Sound.
- **Listen together:** WavTape Jam synchronizes supported playback sessions with friends.
- **A connected setup:** Supported YouTube, Spotify, and Last.fm account integrations, plus WavTape Connect.

Audio quality depends on the recording and source, the quality made available by the provider, network conditions, device hardware, and the selected output route. WavTape exposes playback and output controls; it cannot turn a lower-quality source into a lossless recording.

## Screenshots

<p align="center">
  <img src="assets/home_screen.png" width="165" alt="WavTape Home screen" />
  <img src="assets/player_screen.png" width="165" alt="WavTape Now Playing screen" />
</p>
<p align="center">
  <img src="assets/lyrics_screen.png" width="165" alt="Synchronized lyrics screen" />
  <img src="assets/audio_quality_screen.png" width="165" alt="Audio quality and pipeline settings" />
</p>
<p align="center">
  <img src="assets/library_screen.png" width="165" alt="Local and personal music library" />
  <img src="assets/search_screen.png" width="165" alt="Music search screen" />
</p>

<details>
  <summary><strong>Explore more screens</strong></summary>
  <p align="center">
    <img src="assets/settings_screen.png" width="165" alt="Settings screen" />
    <img src="assets/themes_screen.png" width="165" alt="Appearance and themes screen" />
  </p>
  <p align="center">
    <img src="assets/recap_screen.png" width="165" alt="Listening recap screen" />
    <img src="assets/equalizer_screen.png" width="165" alt="Equalizer screen" />
  </p>
  <p align="center">
    <img src="assets/accounts_connections_screen.png" width="165" alt="Accounts and connections screen" />
    <img src="assets/other_settings_screen.png" width="165" alt="Additional settings screen" />
  </p>
</details>

## Features

### High-fidelity audio

- **Flexible audio quality:** Choose from the quality options exposed by supported playback sources.
- **Bit-Perfect mode:** Bypass WavTape's audio processing when using a compatible output route.
- **USB DAC support:** Route audio through compatible USB DACs, with output information available in the Audio Pipeline.
- **DSD and DoP:** Play supported DSF and DFF files through compatible DAC routes. Native DSD and DSD over PCM require Bit-Perfect mode and suitable hardware.
- **Audio processing:** 15-band equalizer, presets, bass enhancement, stereo processing, and crossfade.
- **Playback diagnostics:** Inspect the active source, audio format, output route, and reported pipeline details.

> Bit-Perfect, DSD, sample-rate, and bit-depth behavior depends on the Android device, DAC, source format, and active audio route. Not every combination is supported by every device.

### Music, library, and discovery

- Search supported online catalogs for tracks, artists, and albums.
- Browse and play music stored on your device by track, album, artist, or folder.
- Create playlists, manage queues, and organize favorites.
- Download supported tracks for offline listening.
- Explore recommendations, artist pages, genre-based discovery, and radio.
- Import supported playlists from other music services.
- Review weekly, monthly, and lifetime listening statistics.
- Follow synchronized lyrics, adjust timing, translate lyrics, and import custom LRC files.

### Player and personalization

- Material 3 interface with Liquid Glass-inspired surfaces.
- Light, dark, and system appearance options.
- Curated themes and configurable colors.
- Album-art-driven accent styling and immersive player backgrounds.
- Custom fonts and adaptable interface elements.
- Gapless playback, crossfade, playback speed, and queue controls.

### Connected music services

Connect supported accounts to bring selected music-library features together:

- **YouTube:** Supported account and library integrations.
- **Spotify:** Supported account, recommendation, and playlist-related integrations.
- **Last.fm:** Listening scrobbling and supported account features.

Available actions vary by service. Account integrations are subject to each provider's authentication, availability, and API behavior.

## WavTape AI

WavTape AI adds optional Gemini-powered tools to the listening experience. Connect your own Google AI Studio API key in **Accounts & Connections → Configure WavTape AI**.

| Tool | What it does |
| --- | --- |
| **AI Recommendations** | Personalizes supported Home recommendations and autoplay. |
| **Mood Radio** | Starts a music station from a selected mood. |
| **AI Pulse** | Presents listening highlights, Sonic DNA, taste changes, and music discovery. |
| **Monthly Pulse Replay** | Revisits listening highlights in an interactive recap. |
| **Lyrics Translation** | Translates selected synchronized lyrics while retaining their timing. |
| **Adaptive Sound** | Uses audio analysis and an AI-proposed strategy to adjust supported sound settings. |

AI features are optional. Model availability, quotas, eligibility, and billing are determined by Google and your Google project. A model appearing in model discovery does not necessarily mean it is free to use. See the [WavTape AI guide](docs/wavtape-ai.md) before configuring the feature.

## WavTape Jam

**Listen together, wherever you are.**

WavTape Jam lets people join a shared listening room with synchronized playback, a shared queue, and room chat.

- Create a private room or join with a six-character room code or invitation link.
- Rooms support up to **5 participants, including the host**.
- Choose **Host Only** or **Collaborative** control mode.
- Assign Host, Co-host, and Guest/Participant roles.
- Share and manage a queue of up to **100 tracks**.
- Use room chat with up to **50 messages of history**.
- Restore your normal playback queue and session when leaving a room.

Each participant resolves shared tracks independently through their own configured playback sources. Track availability can therefore differ by provider or region. Local-only files cannot be shared through Jam.

Read the [WavTape Jam guide](docs/wavtape-jam.md) for setup, room controls, and limitations.

## WavTape Connect

WavTape Connect brings supported device discovery and playback connection options into WavTape. Its available devices and routes depend on the Android device, network, enabled system services, and the receiving device's capabilities.

For troubleshooting, first check that both devices support the same connection method and that the required network or system permissions are available.

## Download and install

<blockquote>
  <strong>Latest release: WavTape 2.4</strong><br />
  Published December 25, 2026.
  <br />
  <a href="https://github.com/rsrathore2196/WavTape/releases/tag/WavTape2.4">View release notes and all APKs</a>
</blockquote>

Choose the APK that matches your device:

| APK | Best for |
| --- | --- |
| [ARM64-v8a](https://github.com/rsrathore2196/WavTape/releases/download/WavTape2.4/WavTape2.4-arm64-v8a.apk) | Most modern 64-bit Android phones and tablets. |
| [ARMv7](https://github.com/rsrathore2196/WavTape/releases/download/WavTape2.4/WavTape2.4-armeabi-v7a.apk) | Compatible 32-bit ARM devices. |
| [Universal](https://github.com/rsrathore2196/WavTape/releases/download/WavTape2.4/WavTape2.4-universal.apk) | Broad ABI compatibility; choose this if you are unsure. |

**Installation**

1. Download the appropriate APK for your device.
2. Open the downloaded file and review Android's installation prompt.
3. Allow installation for the trusted app used to open the APK if Android requests it.
4. Complete installation and open WavTape.

WavTape requires **Android 7.0 (API 24) or later**. For previous releases, visit [GitHub Releases](https://github.com/rsrathore2196/WavTape/releases).

## Technology

| Area | Technology |
| --- | --- |
| Language | Kotlin |
| UI | Jetpack Compose and Material 3 |
| Playback | AndroidX Media3 / ExoPlayer and MediaSession |
| Local persistence | Room and DataStore |
| Networking | OkHttp, Retrofit, and Ktor |
| Image loading | Coil |
| Native audio | C++ with Android NDK and CMake |
| Background work | Android services and WorkManager |
| Build | Gradle Kotlin DSL |

For the main source-code areas and how they fit together, see the [architecture overview](docs/architecture.md).

## Build from source

### Requirements

The project currently uses the following build configuration:

| Tool | Version / requirement |
| --- | --- |
| Android Studio | Panda 3 (2025.3.3 Patch 1) or newer with AGP 9.1.1 support |
| JDK | 17 |
| Android SDK | Platform 37 |
| Android Gradle Plugin | 9.1.1 |
| Gradle wrapper | 9.3.1 |
| Android NDK | 28.2.13676358 |
| CMake | 3.22.1 |

Install the required SDK, NDK, and CMake versions through Android Studio's SDK Manager. The Gradle wrapper downloads the configured Gradle distribution when first run.

### Clone the repository

~~~bash
git clone https://github.com/rsrathore2196/WavTape.git
cd WavTape
~~~

Open the project in Android Studio and allow Gradle sync to complete.

### Optional credentials

A fresh checkout can be used to build the app without adding personal service credentials.

- **Last.fm:** Copy .env.example to .env and add your own Last.fm API key and secret if you are configuring the corresponding developer integration locally. Keep .env private; it is ignored by Git.
- **WavTape AI:** Configure your own Gemini API key in the app under **Accounts & Connections → Configure WavTape AI**. Review Google's current terms, quotas, and pricing.
- Never commit API keys, account cookies, signing files, or other credentials.

### Build and install a debug APK

macOS / Linux:

~~~bash
./gradlew :app:assembleDebug
~~~

Windows:

~~~bat
gradlew.bat :app:assembleDebug
~~~

The debug APK is generated at:

~~~text
app/build/outputs/apk/debug/app-debug.apk
~~~

To install it on a connected Android device:

~~~bash
./gradlew :app:installDebug
~~~

Local release packaging is intentionally guarded in this project. Use the project's release process for signed public APKs; do not distribute unsigned intermediate builds as official releases.

### Run relevant checks

Run the unit tests and Android lint checks:

~~~bash
./gradlew :app:testDebugUnitTest :app:lintDebug
~~~

For instrumentation tests, connect a compatible Android device or start an emulator, then run:

~~~bash
./gradlew :app:connectedDebugAndroidTest
~~~

Windows users can replace ./gradlew with gradlew.bat.

## Documentation and support

| Resource | Description |
| --- | --- |
| [Official website](https://wavtape.pages.dev/) | Product overview and app information. |
| [WavTape AI guide](docs/wavtape-ai.md) | AI setup, model selection, privacy, and billing considerations. |
| [WavTape Jam guide](docs/wavtape-jam.md) | Rooms, roles, synchronization, and limitations. |
| [Architecture overview](docs/architecture.md) | Source layout and major app components. |
| [FAQ](docs/faq.md) | Common installation, audio, AI, and connection questions. |
| [Privacy Policy](docs/privacy-policy.md) | Information handled by the app and connected services. |
| [User Agreement](docs/user-agreement.md) | Terms for using WavTape and its optional integrations. |
| [Release history](https://github.com/rsrathore2196/WavTape/releases) | Version history and downloadable builds. |

Need help or found a problem? Visit the [official Telegram updates channel](https://t.me/WavTapeOfficial) or the [WavTape discussion group](https://t.me/WavTapeDiscussion).

## Contributing

Bug reports, thoughtful suggestions, documentation improvements, and code contributions are welcome.

Please read [CONTRIBUTING.md](CONTRIBUTING.md) before opening an issue or pull request. For larger changes, open an issue first so the proposed approach can be discussed.

## Privacy, disclaimer, and license

WavTape is an independent, open-source Android music player. It is not affiliated with, endorsed by, or an official client of Google, YouTube, YouTube Music, Spotify, Last.fm, or other third-party services.

WavTape does not operate a music-hosting service. Online catalogs, playback, account features, lyrics, and other integrations rely on third-party providers and their availability and terms. Users are responsible for ensuring that their use of the app and any content they access complies with applicable laws and provider terms.

Review the [Privacy Policy](docs/privacy-policy.md) to understand what remains on-device and what information may be sent to connected services. Optional AI requests are subject to Google's Gemini API terms, quotas, and pricing.

The WavTape application source is distributed under the **GNU General Public License v3.0**. Third-party components retain their respective licences and notices. The adapted Backdrop renderer's provenance and notices are documented in [third_party/backdrop/NOTICE.md](third_party/backdrop/NOTICE.md).

- [GNU GPL v3.0](LICENSE/GPL%203.0)
- [Third-party Apache License 2.0 text](LICENSE/APACHE%202.0)
- [Third-party Backdrop notices](third_party/backdrop/NOTICE.md)

---

<div align="center">

  <a href="https://wavtape.pages.dev/">
    <img src="assets/branding/wavtape-lockup.png" width="270" alt="WavTape — Redefining High Fidelity" />
  </a>

  <p><strong>Redefining High Fidelity</strong></p>
  <sub>Built for music lovers. Shaped by listening.</sub>

</div>
