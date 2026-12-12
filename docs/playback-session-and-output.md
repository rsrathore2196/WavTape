# Playback sessions and output

WavTape checkpoints the active queue, selected position, repeat mode, and Media3 shuffle order in an atomic local file. The session resumes paused when the app opens. A queue cleared intentionally is saved as empty. Abrupt process or device loss resumes from the last committed checkpoint. Network sources are resolved again through the current permissions and network quality settings.

## Track sharing

WavTape shares the track title, artist, available public catalogue link, and the official WavTape download link. Supported public artwork can accompany the share. Local files and tracks without a public catalogue URL are shared as text. Links open on the provider’s website where WavTape is unavailable. Android may require you to enable WavTape for the supported links in the app’s **Open by default** settings because the domains are owned by the music providers.

## WavTape Connect

Open **Sound Output Devices → WavTape Connect** and discover compatible receivers on the same network. The app uses the Google Cast SDK default media receiver and Media3. Sender and receiver require compatible Google Cast services. The receiver must be able to fetch the public HTTPS audio directly. Connect transfers compatible unsigned public Internet Archive and JioSaavn audio when the current source policy permits it. In a mixed queue it transfers the contiguous compatible portion around the current track. The full queue remains on the phone. The Audio Pipeline reports the receiver’s available input format. Receiver decoding and physical output quality remain unknown.

The Google default receiver cannot reuse WavTape's private connections or Android file grants. Signed YouTube streams, private add-ons, local files and offline downloads require a receiver-compatible authenticated transport. WavTape currently keeps those sources on the phone. Phone-to-phone pairing is unavailable. Google Cast devices differ in codec handling, and phase, channel, decoder, and physical output measurements are unavailable through the default receiver.

## Intelligent AutoMix

The optional Music & Playback switch analyzes short decoded PCM windows on the device for compatible local files, completed progressive downloads and online recordings with compatible progressive bytes in the playback cache. Cache-only analysis reads available bytes and falls back on a cache miss. Versioned feature vectors are kept in a bounded on-device cache. It estimates rhythmic grid, levels, peaks, and pitch-class information. Compatible pairs use bounded tempo adjustments and overlap timing. A mix with uncertain or unsuitable audio uses a shorter fade or the normal gapless path. Albums with matching artist and album metadata and identified live or continuous mixes stay on the normal gapless path. Bit-Perfect Mode and direct or remote output bypass mixing. When PCM analysis is unavailable, playback uses the normal queue transition.
