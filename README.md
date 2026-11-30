<div align="center">

  <!-- Centered App Logo & Wordmark -->
  <p>
    <a href="https://github.com/rsrathore2196/WavTape">
      <img src="assets/branding/wavtape-logo.png" alt="WavTape Logo" width="130" height="130" style="border-radius: 50%; object-fit: cover;" />
    </a>
    <br />
    <a href="https://github.com/rsrathore2196/WavTape">
      <img src="assets/branding/wavtape-wordmark.png" alt="WavTape" width="230" />
    </a>
  </p>

  <p><b>WavTape</b> is an open-source Android music player with YouTube Music streaming, offline downloads, synced lyrics, and customizable playback and appearance.</p>

  <!-- Badges -->
  <p>
    <a href="https://github.com/rsrathore2196/WavTape/releases"><img src="https://img.shields.io/github/v/release/rsrathore2196/WavTape?style=flat-square&logo=github&label=Release&color=green" alt="Latest Release"></a>
    <a href="https://github.com/rsrathore2196/WavTape/releases/latest"><img src="https://img.shields.io/badge/Download-Latest_APK-green?style=flat-square&logo=android&logoColor=white" alt="Download APK"></a>
    <a href="https://developer.android.com/about/versions/nougat">
  <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 7.0+">
    </a>
  </p>

  <p>
    <a href="https://t.me/WavTapeOfficial"><img src="https://img.shields.io/badge/Telegram-Updates%20%26%20Support-26A5E4?style=flat-square&logo=telegram&logoColor=white" alt="Telegram Updates"></a>
    <a href="https://t.me/WavTapeDiscussion"><img src="https://img.shields.io/badge/Telegram-Discussion-26A5E4?style=flat-square&logo=telegram&logoColor=white" alt="Telegram Discussion"></a>
  </p>

  <p>
    <a href="https://buymeachai.ezee.li/RSRathore"><img src="https://buymeachai.ezee.li/assets/images/buymeachai-button.png" alt="Buy Me A Chai" height="40"></a>
  </p>

  <!-- Quick Navigation -->
  <p>
    <a href="#-app-interface">App Interface</a> •
    <a href="#-key-features">Key Features</a> •
    <a href="#documentation">Documentation</a> •
    <a href="#build">Build</a>
  </p>

</div>

---

## 📸 App Interface

<div align="center">
  <table>
    <tr>
      <td align="center" width="25%">
        <img src="assets/home_screen.png" width="100%" alt="Home Screen" /><br />
        <b>Home View</b>
      </td>
      <td align="center" width="25%">
        <img src="assets/player_screen.png" width="100%" alt="Player View" /><br />
        <b>Now Playing</b>
      </td>
      <td align="center" width="25%">
        <img src="assets/lyrics_screen.png" width="100%" alt="Synced Lyrics View" /><br />
        <b>Synced Lyrics</b>
      </td>
      <td align="center" width="25%">
        <img src="assets/search_screen.png" width="100%" alt="Search Engine" /><br />
        <b>Music Search</b>
      </td>
    </tr>
    <tr>
      <td align="center" width="25%">
        <img src="assets/library_screen.png" width="100%" alt="Library View" /><br />
        <b>Your Library</b>
      </td>
      <td align="center" width="25%">
        <img src="assets/settings_screen.png" width="100%" alt="Settings Hub" /><br />
        <b>Settings Hub</b>
      </td>
      <td align="center" width="25%">
        <img src="assets/themes_screen.png" width="100%" alt="Themes & App UI" /><br />
        <b>Themes & UI</b>
      </td>
      <td align="center" width="25%">
        <img src="assets/audio_quality_screen.png" width="100%" alt="Audio Quality & DSP" /><br />
        <b>Audio & DSP</b>
      </td>
    </tr>
  </table>
</div>

---

## ✨ Key Features

- Stream music, play local files, or save tracks and collections for offline playback.
- Browse recommendations, search for tracks, artists and albums, and organize playlists and liked songs.
- Use synced lyrics, translation, manual timing offsets and custom LRC files.
- Tune playback with a 15-band equalizer, custom presets, crossfade, and bit-perfect output on supported routes.
- Import from connected YouTube Music and Spotify libraries and scrobble to Last.fm.
- Review listening stats, customize Material themes, and back up your library and preferences.
- Connect your own Gemini API key in Accounts & Connections to use WavTape Ai for music, voice controls and recommendations.

## Documentation

- [WavTape Ai and speech components](docs/wavtape-ai.md)
- [YouTube streaming and InnerTubeX](docs/innertubex-streaming.md)
- [Lyrics sources](docs/lyrics-sources.md)
- [Last.fm account login](docs/lastfm-login.md)
- [Equalizer tuning](docs/equalizer-tuning.md)
- [Material theme presets](docs/material-theme-presets.md)
- [Persistent streamed-audio cache](docs/persistent-audio-cache.md)
- [Android benchmarks and baseline profiles](benchmark/README.md)

## Build

Use JDK 17 or later and install Android SDK Platform 37.0.

```sh
git clone https://github.com/rsrathore2196/WavTape.git
cd WavTape
./gradlew :app:assembleDebug
```

## License

WavTape is an independent music player. Access to third-party media is subject to the providers’ terms. See [GPL-3.0](LICENSE/GPL%203.0), [Apache-2.0](LICENSE/APACHE%202.0), and the [backdrop renderer notice](third_party/backdrop/NOTICE.md).

<div align="center">
  <img src="assets/branding/wavtape-lockup.png" alt="WavTape" width="280" />
</div>
