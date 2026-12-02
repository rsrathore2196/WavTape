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

## USB volume and DSD

Music & Playback has three controls for this path. DAC Compatibility Conversion
defaults to on and attempts a compatible native PCM rate or precision when exact
playback fails. DSD Output Mode defaults to Automatic. It tries documented
Native DSD, then DoP, then filtered PCM when Bit-Perfect Mode is enabled. With
Bit-Perfect Mode off, DSD uses PCM conversion. Allow Fixed-Volume USB DACs is off
by default and requires confirmation that an external volume control is available.
This permission is local and must be granted again on another installation.
Fixed-volume output requires unity system volume. A fixed-volume DAC can deliver
full-scale signal, so attenuate the external hardware before connecting it.

USB hardware volume starts at or below −40 dB whenever a safe writable feature
unit is present. Previously used volume may lower the initial gain. An increase
through the player’s output volume slider is verified and ramped in DAC steps.
System volume decreases still apply. A system volume increase alone cannot be
attributed to a deliberate action on a specific DAC and does not raise USB
hardware gain. Devices without a reliable USB identity do not persist volume.

The progressive source path accepts uncompressed mono/stereo DSF and DSDIFF
at DSD64, DSD128, DSD256 and DSD512. Open a local DSD document from a file
manager that declares its DSF, DFF or DSD audio type and grants WavTape read
access. App file media items and approved direct streams use the same parser.
Range support is required for efficient remote seeking. DST-compressed DSDIFF
requires a DST decoder and is currently rejected.
The PCM fallback uses filtered decimation to 88.2 kHz before the ordinary PCM sink.
Streaming-provider eligibility and offline download formats are independent of
these extractor capabilities.

Independent raw DSD and DoP are restricted to the documented Pro-Ject Pre Box
S2 Digital USB profile (VID 2772, PID 0230 in hexadecimal). Raw DSD uses its UAC2
alternate 2 with a big-endian 32-bit slot through DSD512. DoP uses a separate PCM
alternate with 24-bit or 32-bit carriers through DSD256. Both require negotiated
rates, valid descriptors, USB permission and a safe volume path. Unsupported
hardware falls back to PCM. UAC3, USB SuperSpeed companion endpoints, implicit
feedback, multi-input clock selectors and multichannel independent USB are
outside the supported profiles. AAudio exclusive is attempted on verified wired
outputs. Android mixer and AAudio cannot carry the app’s native DSD or DoP route.

Run the following tools only with independently captured digital data. The DSD
tool checks exact canonical payloads, DoP marker continuity, channel order and
frame count before signing an evidence record.

```sh
python3 scripts/verify_dsd_capture.py generate reference.dsf \
  --container dsf --dsd-rate 2822400 --channels 2
python3 scripts/verify_dsd_capture.py compare --help
python3 scripts/verify_dsd_capture.py attest --help
```

DSD evidence is an external lab record. The runtime reports negotiated transport
and currently clean transfers. Only matching trusted PCM evidence can produce
a Physical Test Passed status in the app. No physical DSD evidence or production
lab key is bundled. For each device, exercise pause, seek, USB permission,
disconnect, fixed-volume consent, rate changes and DSD-to-PCM fallback. Capture
the initial and post-seek digital payloads and include intervals around any
transport interruption. Test vectors must be started explicitly in a safe setup.
