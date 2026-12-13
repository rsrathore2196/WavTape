# Native audio validation

Install NDK 28.2.13676358 and CMake 3.22.1 alongside the project's Android SDK.

```sh
sdkmanager 'ndk;28.2.13676358' 'cmake;3.22.1'
bash gradlew :app:assembleDebug
```

The build pins and checks Oboe, libusb and FFmpeg source archives. The
software decoder build requires a POSIX shell and GNU Make. The app ships
libusb as a replaceable shared library and bundles its license with Oboe's
license. Check all native libraries for every packaged ABI with
`llvm-readelf -lW`. Each LOAD segment must have at least 16 KiB alignment.

## Release APK set

```sh
bash gradlew :app:assembleRelease -PwavtapeAbiSplits=true -PwavtapeUnsignedRelease=true
python3 scripts/verify_release_apks.py app/build/outputs/apk/release
```

This produces the unsigned Universal, ARM64-v8a and ARMv7 APKs for the existing
signing process. Universal includes both ARM and both x86 ABIs. The verifier
checks the APKs' native files, matching binaries, compression and 16 KiB ELF
alignment. It also prints the complete APK size and the compressed sizes of
native libraries, DEX files, and resources and assets. Pass `--before` with an
older ARM-only Universal build directory to include a size comparison.

## Controlled hardware tests

Use a test DAC with a safely attenuated output and independent digital capture.
Authorize the USB device through Android and explicitly start the test vector
from your external test setup. The app generates no diagnostic audio in normal
playback. Start at low gain and test mute before connecting headphones or an amp.

- Confirm permission denial and unsupported devices fall back to the operating
  system's output. Test UAC1 and UAC2 separately with the actual negotiated
  interface, clock and packet mode. Exercise disconnect, pause, idle release,
  seek, format transitions, and volume changes.
- Check wired AAudio output with a real wired DAC. Verify a disconnected
  headphone stream stops and never writes to another device. The exclusive
  stream's negotiated format is a different result from physical PCM capture.
- Capture the deterministic reference, decoder output, outgoing PCM and an
  independently measured digital PCM trace. Align the same frame interval
  using capture timestamps and the test setup. Preserve the raw frame sequence,
  format and channel order. Do not resample, repair, or delete frames.

```sh
python3 scripts/verify_pcm_capture.py generate reference.pcm \
  --rate 96000 --channels 2 --valid-bits 24 --format s24le
python3 scripts/verify_pcm_capture.py compare --help
python3 scripts/verify_pcm_capture.py attest --help
```

The assessor must verify that the final trace really came from independent
digital capture or a documented manufacturer digital comparator. A matching app
trace, a DAC display, or an analog capture does not establish that provenance.
Record the capture chain and procedure, then run `attest` with a lab-controlled
signing key kept outside the repository. The script signs only when all traces
match the deterministic reference, including their frame count and exact
normalized SHA-256. Package the lab's public DER key as
`app/src/main/assets/pcm-evidence/trusted.der` and the matching `.evidence` and
`.sig` files in that directory in a trusted build. The application never imports
a signing key or reads evidence from shared storage.

## Active evidence binding

For independent USB, the device digest is SHA-256 over UTF-8 lines containing
`WAVTAPE-USB-DEVICE-1`, decimal USB vendor ID, decimal product ID, and the serial
read under Android USB permission. Keep the original serial private. The host
digest hashes Android's build fingerprint in UTF-8 without a newline.

The transport-configuration file contains the following UTF-8 values on separate
lines, ending with a newline:

```text
WAVTAPE-USB-CONFIG-1
<raw USB descriptor bytes SHA-256>
<UAC version>
<control interface number>
<streaming interface number>
<alternate setting>
<OUT endpoint address>
<feedback endpoint address, or zero>
<clock source ID, or zero>
<stream interval>
<feedback interval, or zero>
<bytes per frame>
<maximum bytes per packet>
<master volume feature unit ID>
<verified raw volume word as an unsigned decimal integer>
```

For routes with multi-input clock selectors, append one
`selector:<entity ID>:<selected pin>` line per selector in ascending entity
order. Routes without these selectors keep the existing configuration digest.
The app also matches the output format, valid bits, sample rate, channels, and
backend. It shows the historical test result only while a matching route is
passing current verification. A changed source, seek, format, clock, route, mute,
gain, or transport failure withdraws that result until matching evidence is
established. Android mixer and AAudio results are reported separately. They do
not bind attestations without a stable measured hardware identity. Default
builds contain no lab trust key or physical attestations.

## USB volume and DSD

Music & Playback retains Bit-Perfect Mode, DSD Output Mode, DAC Compatibility
Conversion, and Allow Fixed-Volume USB DACs. Direct DSD and DoP require
Bit-Perfect Mode. Automatic tries Native DSD, DoP, then PCM. DAC Compatibility
Conversion defaults to on. Fixed-volume output is off by default and requires
external attenuation, confirmation for the connected USB route, and unity
Android media volume. The setting clears after disconnect or process restart.
Confirm it again for the current DAC. Android versions that cannot identify
the current route may decline authorization.
A fixed-volume DAC can deliver full scale. Attenuate external equipment before
connecting the DAC or the amplifier.

A writable USB feature unit starts at or below −40 dB and remembered gain can
lower startup further. The player’s existing volume slider shows the independent
DAC’s verified hardware gain when available. A focused app can apply deliberate
system volume-key events to the same active hardware path. Other Android media
volume changes can attenuate or mute. Unmute does not authorize a gain increase.
An actual clock, gain or mute change invalidates configuration-specific evidence.

The progressive extractor accepts mono and stereo DSF and uncompressed DFF at
DSD64 through DSD1024. DST-compressed DFF at DSD64 through DSD256 uses the native
DST decoder and retains the original DSD payload. The decoder supports bounded
single- and multi-segment predictor and probability tables and validates the
optional original-DSD frame CRC defined by DSDIFF 1.5. Invalid and unsupported
frames fail before submitting audio. A seek can load a bounded DSTI table from
the end of a seekable file and verifies the selected frame before using it.
Without a valid table it walks frame headers from the nearest verified sparse
anchor, without decoding all skipped audio. Remote seeking depends on the
data source's range support.

Use Library → Local files for indexed MediaStore audio and explicitly
selected folders or files. The index verifies playable containers, reads
available tags and stores artwork privately. It supports paging and
tracks, albums, artists and folders. Query pages, counts and complete playback
queues use the same mounted-volume, persisted-grant and filter criteria. On
Android 11 and later, the index keeps a MediaStore version and generation
per volume. Specific change notifications can refresh just the changed rows.
Full scans reconcile removals independently after the corresponding volume
or folder finishes enumerating. Older Android versions and broad notifications
can require a complete identity pass. Storage providers that hide generic
audio from MediaStore require explicit folder or document access.

The library keeps favourite, playlist, history and saved-queue identities
when storage or access disappears. Playback checks the current authorized
location on the loader before opening audio. MediaStore and authorized
document aliases for one file retain independent access state. Temporary
access failures can be retried, and authoritative scans reconcile deletions
per source. App-managed downloads use private storage and their existing
download index.

A move to a different URI can retain identity when the old locations are
confirmed missing, the match is unique, and the full SHA-256 digest agrees.
WavTape streams the entire recording through a bounded buffer on its
background I/O lane and stores the digest in the private catalogue. Existing
tracks receive a digest while the source remains accessible. Likely
relocations take priority. A sampled fingerprint identifies candidates and
cannot authorize a move. Historical files that disappeared before a
complete digest was saved require an existing provider identity. Original
recordings are only read, and independent copies keep separate identities.
Device-private download cache files belong to the downloads index, while
independent user-owned copies remain in the local catalogue.

An exact URI can retain multiple source associations. Losing one grant
leaves other authorized associations usable. Temporary failures retry with
bounded backoff and receive a new retry budget on storage or grant recovery.
The 96 MiB private artwork cache uses deduplicated thumbnails up to 512 px.
Visible tracks, albums and artists request missing artwork progressively.
Device-local URIs, fingerprints, artwork paths and folder preferences stay
outside portable backups.

The converter primes its filter with source bytes preceding the seek,
compensates filter delay and drains to the recording's PCM duration. If USB
fails, the PCM converter uses retained original payload to reconstruct its
phase when the corresponding source position and history are available.

The native two-stage FIR converter uses 88.2, 176.4 or 352.8 kHz PCM. It
prefers a compatible active mixer rate, then a compatible direct PCM
configuration, then the lowest compatible advertised rate. For unknown
routes it uses 88.2 kHz. All three use the same ultrasonic low-pass and headroom. The
Kotlin implementation is the reference fallback. Decoder precision recovery
uses a bounded set of platform requests per output period. The software
fallback uses FFmpeg 8.0.2 with only FLAC and ALAC enabled. Media3 retains
the existing extractor, timeline and audio sink. The software decoder emits
PCM16, packed PCM24 or PCM32 and checks decoded layout, rate and precision.
The host test vectors include actual FLAC files and ALAC in MP4 generated by
stream-copying Apple reference encoder output. The container tests compare
samples emitted through the Media3 software codec adapter against independent
PCM references. Media3 1.6.1 is needed to recognize the FLAC header’s
explicit 32-bit sample-size code and deliver each frame to the software
decoder.
Media3’s internal float resampler is downstream of the app’s exact decoder
boundary, so its convention does not establish decoder precision.

### Direct USB profiles

| Exact USB identity | Native packing and limit | DoP limit |
| --- | --- | --- |
| Pro-Ject Pre Box S2 Digital, `2772:0230` | UAC2 alternate 2, 32-bit BE, DSD512 | DSD256 on the corresponding alternate 1 |
| Mola Mola Tambaqui, `20b1:3089` | UAC2 alternate 2, 32-bit BE, DSD256 | DSD256 on the corresponding alternate 1 |
| Nagra HD DAC, `139f:5504` | UAC2 alternate 2, 32-bit BE, DSD128 | No profile |
| Bryston BDA-3, `1db5:0003` | UAC2 alternate 3, 32-bit BE, DSD256 | No profile |
| NuPrime DAC-9, `16d0:09db` | UAC2 alternate 3, 32-bit BE, DSD256 | DSD128 on the corresponding alternate 1 |
| Audiolab M-DAC+, `2622:0041` | UAC2 alternate 3, 32-bit BE, DSD256 | No profile |
| Amanero Combo384, `16d0:071a`, firmware `0199` | UAC2 alternate 2, 32-bit LE, DSD128 | No profile |
| Amanero Combo384, `16d0:071a`, firmware `019b` or `0203` | UAC2 alternate 2, 32-bit BE, DSD128 | No profile |

These identities and word orders follow the Linux USB audio quirk table.
The Mola Mola, Pro-Ject and NuPrime specifications document native DSD and DoP.
The native driver and Kotlin descriptor parser use the same compatibility
registry. Before writing, the driver reconfirms the active configuration,
format descriptor, connected USB interface and carrier bandwidth. Unknown
hardware uses the PCM path. For a paused and quiescent native device, the DSD
sink can release the lease and replay only the known unplayed part of its
bounded history. During an active USB failure the sinks can freeze the audio
queue and recover its unsubmitted suffix. Frames in transfers with uncertain
completion are ineligible for replay. Same-rate DAC-limited USB maps frames one-to-one. Rate-converted USB can
also recover the source suffix beyond the last submitted sinc window. The
transition can omit overlapping or uncertain frames. Converted transports
reject partial-write results that disagree with the actual buffer position
and disallow replay when that accounting becomes uncertain. An AAudio failure
can recover only data that the app can establish the stream never accepted.
The earlier interruption remains in verification and withdraws matching
historical evidence.

No current direct profile enables a 1.4112 MHz or 2.8224 MHz carrier. DSD1024
uses PCM. UAC1 and UAC2 can open up to eight PCM channels when the USB layout
matches Android's channel order. UAC2 supports a bounded clock-selector path
with readback and SuperSpeed/SuperSpeedPlus isochronous companions when the
active link and interval capacity are verified. UAC3, implicit feedback,
channel-only gain and multichannel DSD remain unsupported.
AAudio and Android’s mixer retain their
existing PCM paths. Decoded PCM transport is reported by backend, separately
from lossless source verification and physical capture.

## Verifying a DSD configuration

The app can load a signed `.dsd-evidence` file and companion `.sig` from
`app/src/main/assets/pcm-evidence/` with the same trusted public DER key used
for PCM. Use a distinct basename for each record. Generate or capture the
reference, decoder, outgoing and independent digital traces. Compare their
normalized payloads and sign using the lab’s offline key.

```sh
python3 scripts/verify_dsd_capture.py generate reference.dsf \
  --container dsf --dsd-rate 2822400 --channels 2
python3 scripts/verify_dsd_capture.py compare --help
python3 scripts/verify_dsd_capture.py attest --help
```

Use the USB configuration serialization above with the first line changed to
`WAVTAPE-USB-DSD-CONFIG-1`. Raw descriptors bind the firmware revision and
connected interfaces. The record also binds the source format, packing, DSD
rate, carrier, channels, frame count and exact normalized hashes. Mute, unknown
hardware gain, an interrupted stream or a mismatching route withdraws the
historical test status. No lab public key or hardware evidence is bundled.
These tools never play a signal. Physical release testing requires separately
authorized digital capture for each profile and safe output attenuation.

## DST decoder and repeatable host checks

`libwavtape_dst.so` contains a derivative of the FFmpeg 8.0 DST decoder by
Peter Ross, licensed under LGPL-2.1-or-later. It is separately linked. The
corresponding source is in `app/src/main/cpp/audio/dst_frame.cpp`,
`dst_frame.h`, and `dst_jni.cpp`. Build with the documented NDK and CMake.
To test with a modified library, build the app from source or replace the
ABI-specific `libwavtape_dst.so` in an unsigned APK and sign that test package
with your own key.

The FFmpeg FATE fixture `dst/dst-64fs44-2ch.dff` has SHA-256
`29d305bd19731ce079324ed14ac17254f254115d7787b5646a943e367b238ed0`.
Its complete byte-interleaved decoded DSD hashes to
`ee40773c17776868b67c4690e9d7a0ea8b253bd11c44f876eaed85db6d231f0c`,
checked against the independent Philips decoder. The extractor test checks
the corresponding canonical payload, with and without the DSDIFF CRC chunks.
The synthetic two-segment reference vector's raw output SHA-256 is
`96256272d2de107c13af78fb83a51238181bd46796ae3674e71882d96542da26`,
also checked against the independent Philips decoder.
Separate tests compare segmented DST128 and DST256 frames to the Philips
reference with its per-bit table sized for DSD256. A raw DST256 frame is
also compared to its original payload.
The fixture stays outside the repository. The JNI tests use host builds of the
actual decoder and decimator. To run those tests, set
`WAVTAPE_DST_FATE_FIXTURE` to the fixture path and `WAVTAPE_DSD_NATIVE_TEST=1`,
then set the Gradle test JVM’s `java.library.path` to the host JNI build.

For the FLAC and ALAC JNI test, use a host build of the exact pinned libraries
and JNI wrapper. `scripts/generate_lossless_test_vectors.py` makes six
reference vectors using Xiph's libFLAC and Apple's ALAC reference encoder
with ffprobe for packet extraction. Set `WAVTAPE_LOSSLESS_FIXTURES` to
their directory. Tests compare all original 16-, 24- and 32-bit samples,
including the final partial packet and decoding after a flush.
