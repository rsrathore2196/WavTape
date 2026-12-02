# Native audio validation

Install NDK 28.2.13676358 and CMake 3.22.1 alongside the project's Android SDK.

```sh
sdkmanager 'ndk;28.2.13676358' 'cmake;3.22.1'
./gradlew :app:assembleDebug
```

The build pins and checks the source archives for Oboe and libusb. The app ships
libusb as a replaceable shared library and bundles its license with Oboe's
license. Check all native libraries for every packaged ABI with
`llvm-readelf -lW`. Each LOAD segment must have at least 16 KiB alignment.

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
Android media volume. Reconfirm after device reconnection or an app restart.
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
DST decoder and retains the original DSD payload. It supports the common
single-segment coding mode and validates the optional original-DSD frame CRC
defined by DSDIFF 1.5. Unrecognized coding modes fail before submitting that
frame. Compressed seeks use sparse verified offsets as the file is read.
A seek into an unread part starts at the nearest known frame interval and may
need additional reading. Remote progress and seeking depend on the data source.

Open local files from a file manager that provides the DSF, DFF, or DSD audio
type and grants WavTape read access. WavTape uses DSD container duration and
recognized title, artist and album tags when available. It keeps the existing
explicit document, queue and history flow. Device-wide MediaStore discovery,
DSD album-art persistence and sample-exact filter preroll after seeks are
outside this implementation. The decimator resets its history after a seek,
compensates the filter delay and drains to the duration of the PCM conversion.

The native two-stage FIR converter normally uses 88.2 kHz PCM. It can use
176.4 or 352.8 kHz where the active route advertises those rates and its input
supports them. All three use the same ultrasonic low-pass and headroom. The
Kotlin implementation is the reference fallback. Decoder precision recovery
requests suitable integer or float PCM from available FLAC and ALAC decoders.
It tries a different eligible decoder once after measured precision reduction.
Genuine 32-bit samples require a decoder that actually emits integer PCM.
Media3’s internal float resampler is downstream of the app’s exact decoder
boundary, so its convention does not establish decoder precision.

### Direct USB profiles

| Exact USB identity | Native packing and limit | DoP limit |
| --- | --- | --- |
| Pro-Ject Pre Box S2 Digital, `2772:0230` | UAC2 alternate 2, 32-bit BE, DSD512 | DSD256 on the corresponding alternate 1 |
| Mola Mola Tambaqui, `20b1:3089` | UAC2 alternate 2, 32-bit BE, DSD256 | DSD256 on the corresponding alternate 1 |
| Amanero Combo384, `16d0:071a`, firmware `0199` | UAC2 alternate 2, 32-bit LE, DSD128 | No profile |
| Amanero Combo384, `16d0:071a`, firmware `019b` or `0203` | UAC2 alternate 2, 32-bit BE, DSD128 | No profile |

These identities and word orders follow the Linux USB audio quirk table.
The Mola Mola and Pro-Ject specifications document native DSD and DoP.
The native driver and Kotlin descriptor parser use the same compatibility
registry. Before writing, the driver reconfirms the active configuration,
format descriptor, connected USB interface and carrier bandwidth. Unknown
hardware uses the PCM path. For a paused and quiescent native device, the DSD
sink can release the lease and replay only the known unplayed part of its
bounded history. Frames with uncertain transfer completion are never replayed.

No current direct profile enables a 1.4112 MHz or 2.8224 MHz carrier. DSD1024
therefore uses PCM. UAC3, SuperSpeed companion endpoints, implicit feedback,
multi-input clock selectors, and multichannel independent USB remain outside
the supported profiles. AAudio and Android’s mixer retain their existing PCM
paths, with exclusive or Android mixer evidence separate from physical capture.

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
The fixture stays outside the repository. The JNI tests use host builds of the
actual decoder and decimator. To run those tests, set
`WAVTAPE_DST_FATE_FIXTURE` to the fixture path and `WAVTAPE_DSD_NATIVE_TEST=1`,
then set the Gradle test JVM’s `java.library.path` to the host JNI build.
