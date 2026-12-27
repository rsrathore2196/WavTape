# WavTape FAQ

## Compatibility and installation

### Which Android versions are supported?

WavTape requires **Android 7.0 (API 24) or later**. Some audio output features depend on newer Android versions or compatible hardware.

### Which APK should I download?

The latest release provides ARM64-v8a, ARMv7, and Universal APKs. ARM64-v8a is intended for most modern Android devices. ARMv7 is for compatible 32-bit ARM devices. Universal is the broad-compatibility option if you are unsure.

Always download APKs from the [official GitHub Releases page](https://github.com/rsrathore2196/WavTape/releases).

### Will installing a new version delete my playlists or settings?

An in-place update normally retains app data when Android accepts it as an update to the same installed app. Back up important data before reinstalling, changing signing variants, or troubleshooting storage issues.

## Music and audio

### Does every track play in lossless or hi-res quality?

No. The quality available depends on the source recording, the provider and account access, network conditions, the selected quality setting, and the device's output route. WavTape cannot create lossless detail that is not present in the source.

### What does Bit-Perfect mode do?

Bit-Perfect mode bypasses WavTape's processing for supported output paths so the audio can be passed through without the app's normal DSP changes. Whether the device and DAC actually support the requested format depends on the complete output route. Check the Audio Pipeline for the reported route and verification details.

### Does DSD work on every Android phone?

No. Native DSD and DSD over PCM require Bit-Perfect mode and a compatible USB DAC and output route. Supported file types and compressed formats also matter. Other routes may require PCM conversion.

### Why can the audio format or sample rate change?

The source, Android audio framework, Bluetooth or USB route, DAC capabilities, and active processing can affect the output format. A track's source format is not necessarily the format delivered by the final output device.

### Can I play music stored on my phone?

Yes. WavTape includes a local library for browsing supported audio files by track, album, artist, or folder.

### Can I listen offline?

WavTape supports offline downloads for supported tracks and playback of local audio files. Online discovery, account synchronization, and streaming still require network access.

## WavTape AI

### Is WavTape AI required?

No. WavTape AI is optional. Core music playback and other non-AI features do not require a Gemini API key.

### How do I configure WavTape AI?

Open **Accounts & Connections → Configure WavTape AI**, add your own Google AI Studio API key, and enable the feature. Follow the [WavTape AI guide](wavtape-ai.md) for model selection and privacy details.

### Is Gemini usage always free?

No. Model availability does not establish free-tier eligibility. Usage limits, pricing, billing, and regional access are controlled by Google and depend on your project. Review Google's current [Gemini API pricing](https://ai.google.dev/gemini-api/docs/pricing) and the app's AI guide before use.

### What information is sent to Gemini?

The data varies by feature. The [Privacy Policy](privacy-policy.md) and [WavTape AI guide](wavtape-ai.md) explain which information may be sent for recommendations, lyrics translation, AI Pulse, and Adaptive Sound.

## WavTape Jam

### How many people can join one room?

A room supports up to **5 participants, including the host**.

### Why does a track play for one participant but not another?

Every participant resolves the track independently using their own configured playback sources. Provider access, account status, and regional availability can differ.

### Can Jam share a track from my local storage?

No. Local-only tracks are blocked from sharing so private file paths and URIs are not transmitted and other listeners are not sent a track they cannot resolve.

### How large can the shared queue and chat history become?

The shared queue supports up to **100 tracks**. Room chat retains up to **50 messages** of history, with a maximum of **500 characters per message**.

See the [WavTape Jam guide](wavtape-jam.md) for room roles, control modes, and troubleshooting.

## Accounts, connections, and privacy

### Are YouTube, Spotify, and Last.fm official WavTape services?

No. They are third-party services with their own terms, account requirements, and availability. WavTape is an independent client and is not endorsed by those providers.

### Does WavTape host or own the music?

WavTape does not operate a music-hosting catalogue. Online playback and discovery depend on third-party providers, and local playback uses files available on your device. You are responsible for using content in accordance with applicable laws and provider terms.

### Where can I read about data handling?

Read the [Privacy Policy](privacy-policy.md) and [User Agreement](user-agreement.md). These documents describe on-device data, connected accounts, and optional AI requests.

## Development

### How do I build WavTape from source?

Follow the [Build from source](../README.md#build-from-source) instructions in the main README.

### How can I report a bug or contribute?

Open an issue in the [GitHub repository](https://github.com/rsrathore2196/WavTape/issues) with clear reproduction steps, or read [CONTRIBUTING.md](../CONTRIBUTING.md) before submitting a pull request.
