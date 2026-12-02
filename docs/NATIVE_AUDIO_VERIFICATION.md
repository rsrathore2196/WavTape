# Native audio validation

Install NDK 28.2.13676358 and CMake 3.22.1 alongside the project's Android SDK.

```sh
sdkmanager 'ndk;28.2.13676358' 'cmake;3.22.1'
./gradlew :app:assembleDebug
```

The build pins and checks the source archives for Oboe and libusb. The app ships
libusb as a replaceable shared library and bundles its license with Oboe's
license. Check both native libraries for every packaged ABI with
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
