# Playback sessions and output

WavTape checkpoints the active queue, selected position, repeat mode, and Media3 shuffle order in an atomic local file. The session resumes paused when the app opens. A queue cleared intentionally is saved as empty. Abrupt process or device loss resumes from the last committed checkpoint. Network sources are resolved again through the current permissions and network quality settings.

## Track sharing

WavTape shares a title, artist, and a public catalogue link when an exact public YouTube Music or JioSaavn link is available. Supported public artwork can accompany the share. Local files and tracks without a public catalogue URL are shared as text. Links open on the provider’s website where WavTape is unavailable. Android may require you to enable WavTape for the supported links in the app’s **Open by default** settings because the domains are owned by the music providers.

## WavTape Connect

Open **Sound Output Devices → WavTape Connect** and discover compatible receivers on the same network. The app uses the Google Cast SDK default media receiver and Media3. Sender and receiver require compatible Google Cast services. The receiver must be able to fetch the public HTTPS audio directly. This implementation transfers supported public, unsigned Internet Archive audio while the source is enabled at Maximum quality, and reports the receiver’s available input format without assuming the receiver’s decoded or physical output quality.

Authenticated streams, private add-ons, signed URLs, local files, and offline downloads stay on the sender. Those sources would require an authorized receiver and a secure receiver-readable media transport. Google Cast devices differ in codec handling, and phase, channel, decoder, and physical output measurements are unavailable through the default receiver.

## Intelligent AutoMix

The optional Music & Playback switch analyzes short decoded PCM windows on the device for compatible local files and completed progressive downloads. It estimates rhythmic grid, levels, peaks, and pitch-class information. Compatible pairs use bounded tempo adjustments and overlap timing. A mix with uncertain or unsuitable audio uses a shorter fade or the normal gapless path. Albums with matching artist and album metadata and identified live or continuous mixes stay on the normal gapless path. Bit-Perfect Mode and direct or remote output bypass mixing. Protected and unanalysed streaming tracks use the normal queue transition.
