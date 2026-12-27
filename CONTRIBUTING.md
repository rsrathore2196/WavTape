# Contributing to WavTape

Thank you for your interest in improving WavTape. Useful contributions include bug fixes, playback and performance improvements, accessibility work, UI refinements, documentation, and carefully scoped feature proposals.

Please keep contributions focused and preserve existing behavior unless a change is explicitly part of the proposal.

## Before you start

1. Check the [existing issues](https://github.com/rsrathore2196/WavTape/issues) and [discussions](https://t.me/WavTapeDiscussion) for related reports or proposals.
2. For a substantial feature or architectural change, open an issue first and describe the problem, intended behavior, and likely impact.
3. For a bug report, include the app version, Android version, device details where relevant, steps to reproduce, expected behavior, actual behavior, and useful logs or screenshots. Remove account details, tokens, private URLs, and personal information from attachments.

## Development setup

See [Build from source](README.md#build-from-source) for the supported Android Studio, SDK, JDK, NDK, and CMake versions.

~~~bash
git clone https://github.com/rsrathore2196/WavTape.git
cd WavTape
~~~

Open the project in Android Studio and let Gradle sync finish before editing.

## Making a change

- Keep the change limited to the issue or behavior being addressed.
- Follow the patterns already used in the relevant package.
- Avoid unrelated formatting, renaming, dependency upgrades, or broad refactors.
- Preserve playback-session, queue, media-session, account, and persistence behavior unless the task specifically requires changing it.
- Keep UI changes adaptive across compact and large screens, portrait and landscape, and different font/display sizes.
- Consider lifecycle, coroutine cancellation, offline behavior, and error recovery when changing asynchronous work.
- For audio-path changes, consider source format, sample rate, channel count, output route, DSP, and supported hardware.
- Update documentation when a user-visible behavior, setup requirement, or limitation changes.

## Secrets and private configuration

Never commit:

- API keys, Gemini credentials, Last.fm secrets, access tokens, cookies, or session data.
- .env files containing real values.
- Signing keystores, signing properties, or release credentials.
- Private logs, personal listening data, or local media files.

Use placeholders in examples. The repository's .gitignore already excludes common local environment and signing files; still review every file before committing.

## Build and test

Run the checks that are relevant to the change. Avoid unrelated or unnecessarily expensive test suites.

For common app changes:

~~~bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
~~~

For changes requiring device or emulator validation:

~~~bash
./gradlew :app:connectedDebugAndroidTest
~~~

Build a debug APK with:

~~~bash
./gradlew :app:assembleDebug
~~~

On Windows, use gradlew.bat instead of ./gradlew.

A successful build does not replace device testing for behavior that depends on a real audio route, USB DAC, Bluetooth device, casting receiver, account provider, or network condition. State what you actually tested and what you could not test.

## Pull requests

A useful pull request includes:

- A clear summary of the problem and the intended fix.
- The relevant issue link, when one exists.
- A short explanation of the implementation and any trade-offs.
- The tests and manual checks performed, including device/Android details when relevant.
- Before-and-after screenshots or a short recording for visible UI changes.
- Documentation updates for new setup steps, settings, or limitations.

Keep each pull request focused. Do not combine unrelated cleanup with a bug fix or feature implementation.

## Licensing

By submitting a contribution, you agree that it may be distributed under the project's applicable open-source licence. Preserve existing copyright notices and third-party attributions. See the [README licensing notes](README.md#privacy-disclaimer-and-license) and [Backdrop third-party notice](third_party/backdrop/NOTICE.md).
