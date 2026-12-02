#!/usr/bin/env python3
"""Compare or attest raw DSD traces offline. This tool never opens an audio device."""

import argparse
import datetime
import hashlib
import json
import re
import struct
import subprocess
import sys
from pathlib import Path

from verify_pcm_capture import DIGITAL_CAPTURE_METHODS, MAX_VECTOR_FRAMES, MIN_EVIDENCE_FRAMES, digest_record

DSD_RATES = (2_822_400, 5_644_800, 11_289_600, 22_579_200, 45_158_400)
NATIVE_FORMATS = ("native-dsd32be", "native-dsd32le")
FORMATS = ("dsd-msb", "dop24le", "dop32le", *NATIVE_FORMATS)
TRANSPORTS = FORMATS[1:]
DOP_BYTES = {"dop24le": 3, "dop32le": 4}
DOP_MARKERS = (0x05, 0xFA)
CANONICAL_BLOCK_FRAMES = 4096
DSF_BLOCK_BYTES = 4096
DSD_SILENCE = 0x69
EVIDENCE_SCHEMA = "WAVTAPE-DSD-EVIDENCE-1"


def wire_frame_rate(dsd_rate, fmt):
    if dsd_rate not in DSD_RATES or fmt not in FORMATS:
        raise ValueError("unsupported DSD rate or capture format")
    rate = dsd_rate // (32 if fmt in NATIVE_FORMATS else 16)
    return rate


def vector(frames, channels):
    """Yield frame-major, chronological MSB-first pairs of bytes for each channel."""
    for frame in range(frames):
        sample = bytearray()
        for channel in range(channels):
            state = (frame * 0x9E3779B9 + (channel + 1) * 0x85EBCA6B) & 0xFFFFFFFF
            state ^= state >> 16
            state = (state * 0x7FEB352D) & 0xFFFFFFFF
            state ^= state >> 15
            first = state & 0xFF
            # Balance the number of ones in each pair. This is a bit test
            # fixture, and every playback requires appropriately low gain.
            sample.extend((first, first ^ 0xFF))
        yield bytes(sample)


def generate(output, rate, channels, frames, container):
    if rate not in DSD_RATES or not 0 < frames <= MAX_VECTOR_FRAMES or not 1 <= channels <= 32:
        raise ValueError("unsupported DSD rate, channel count or frame count")
    if container not in ("dsd-msb", "dsf") or (container == "dsf" and channels > 2):
        raise ValueError("DSF fixture generation supports mono and stereo")
    with open(output, "xb") as stream:
        if container == "dsd-msb":
            stream.writelines(vector(frames, channels))
            return

        frames_per_block = DSF_BLOCK_BYTES // 2
        blocks = (frames + frames_per_block - 1) // frames_per_block
        data_size = blocks * DSF_BLOCK_BYTES * channels
        stream.write(struct.pack("<4sQQQ", b"DSD ", 28, 92 + data_size, 0))
        stream.write(struct.pack("<4sQ6IQ2I", b"fmt ", 52, 1, 0, channels, channels,
                                 rate, 8, frames * 16, DSF_BLOCK_BYTES, 0))
        stream.write(struct.pack("<4sQ", b"data", 12 + data_size))
        samples = iter(vector(frames, channels))
        for first_frame in range(0, frames, frames_per_block):
            planes = [bytearray([DSD_SILENCE]) * DSF_BLOCK_BYTES for _ in range(channels)]
            for frame in range(min(frames_per_block, frames - first_frame)):
                sample = next(samples)
                for channel, plane in enumerate(planes):
                    plane[frame*2:frame*2+2] = sample[channel*2:channel*2+2]
            stream.writelines(planes)


class CaptureReader:
    """Normalize a trace without guessing mark phase or rearranging the frame sequence."""

    def __init__(self, stream, fmt, channels):
        self.stream = stream
        self.fmt = fmt
        self.channels = channels
        self.frames = 0
        self.next_marker = None

    def read(self):
        sample_bytes = DOP_BYTES.get(self.fmt, 4 if self.fmt in NATIVE_FORMATS else 2)
        wire_frame_bytes = sample_bytes * self.channels
        is_native = self.fmt in NATIVE_FORMATS
        frames = CANONICAL_BLOCK_FRAMES // 2 if is_native else CANONICAL_BLOCK_FRAMES
        data = self.stream.read(wire_frame_bytes * frames)
        if len(data) % wire_frame_bytes:
            raise ValueError(f"incomplete {self.fmt} frame at normalized frame {self.frames}")
        if self.fmt == "dsd-msb":
            self.frames += len(data) // wire_frame_bytes
            return data

        frame_bytes = 2 * self.channels
        decoded = bytearray(len(data) // wire_frame_bytes * frame_bytes * (2 if is_native else 1))
        view = memoryview(data)
        dest = 0
        for i in range(0, len(data), wire_frame_bytes):
            if is_native:
                for channel in range(self.channels):
                    start = i + 4 * channel
                    output = dest + 2 * channel
                    word = view[start:start+4]
                    if self.fmt == "native-dsd32le":
                        word = bytes(word)[::-1]
                    decoded[output:output+2] = word[:2]
                    decoded[output+frame_bytes:output+frame_bytes+2] = word[2:]
                dest += 2 * frame_bytes
                self.frames += 2
            else:
                marker = data[i + sample_bytes - 1]
                if marker not in DOP_MARKERS or (self.next_marker is not None and marker != self.next_marker):
                    raise ValueError(f"invalid DoP marker at frame {self.frames}")
                for channel in range(self.channels):
                    start = i + sample_bytes * channel
                    if data[start + sample_bytes - 1] != marker:
                        raise ValueError(f"DoP marker mismatch at frame {self.frames}, channel {channel}")
                    if sample_bytes == 4 and data[start] != 0:
                        raise ValueError(f"nonzero DoP alignment byte at frame {self.frames}, channel {channel}")
                    decoded[dest] = data[start + sample_bytes - 2]
                    decoded[dest + 1] = data[start + sample_bytes - 3]
                    dest += 2
                self.next_marker = marker ^ 0xFF
                self.frames += 1
        return decoded


def compare(reference, reference_format, capture, capture_format, channels):
    if not 1 <= channels <= 32 or reference_format not in FORMATS or capture_format not in FORMATS:
        raise ValueError("unsupported channel count or capture format")
    reference_hash = hashlib.sha256()
    capture_hash = hashlib.sha256()
    mismatch = None
    with open(reference, "rb") as expected, open(capture, "rb") as observed:
        original = CaptureReader(expected, reference_format, channels)
        result = CaptureReader(observed, capture_format, channels)
        while True:
            initial_frame = original.frames
            a, b = original.read(), result.read()
            if not a and not b:
                break
            reference_hash.update(a)
            capture_hash.update(b)
            if mismatch is None and a != b:
                offset = next((i for i, (left, right) in enumerate(zip(a, b)) if left != right),
                              min(len(a), len(b)))
                frame, lane = divmod(offset, 2 * channels)
                mismatch = {"frame": initial_frame + frame, "channel": lane // 2}
                if offset < min(len(a), len(b)):
                    mismatch["bit_in_frame"] = 8 * (lane % 2) + 8 - (a[offset] ^ b[offset]).bit_length()
    if original.frames == 0:
        raise ValueError("reference DSD payload is empty")
    return {
        "payload_identical": mismatch is None,
        "first_mismatch": mismatch,
        "reference_frames": original.frames,
        "capture_frames": result.frames,
        "reference_normalized_sha256": reference_hash.hexdigest(),
        "capture_normalized_sha256": capture_hash.hexdigest(),
    }


def attest(args):
    """Sign matching digital traces. Only the signing lab can establish capture provenance."""
    for digest in (args.device_sha256, args.host_build_sha256):
        if re.fullmatch(r"[a-f0-9]{64}", digest) is None:
            raise ValueError("expected lowercase SHA-256 device and host identifiers")
    tested_at = datetime.datetime.fromisoformat(args.tested_at_utc.replace("Z", "+00:00"))
    now = datetime.datetime.now(datetime.timezone.utc)
    if tested_at.utcoffset() != datetime.timedelta(0) or not 0 < tested_at.timestamp() <= now.timestamp():
        raise ValueError("expected a valid nonfuture UTC capture timestamp")
    if args.output.suffix != ".dsd-evidence":
        raise ValueError("use a .dsd-evidence suffix for the signed record")

    formats = {"reference": "dsd-msb", "decoder": "dsd-msb", "outgoing": args.outgoing_format,
               "capture": args.capture_format}
    for fmt in formats.values():
        wire_frame_rate(args.dsd_rate, fmt)
    hashes = {}
    for stage in ("decoder", "outgoing", "capture"):
        result = compare(args.reference, formats["reference"], getattr(args, stage), formats[stage], args.channels)
        if not result["payload_identical"]:
            raise ValueError(f"{stage} DSD payload differs from the reference at {result['first_mismatch']}")
        hashes["reference"] = result["reference_normalized_sha256"]
        hashes[stage] = result["capture_normalized_sha256"]
        frames = result["reference_frames"]
    if not MIN_EVIDENCE_FRAMES <= frames <= MAX_VECTOR_FRAMES:
        raise ValueError(f"evidence requires {MIN_EVIDENCE_FRAMES} to {MAX_VECTOR_FRAMES} canonical frames")
    generated = hashlib.sha256()
    for frame in vector(frames, args.channels):
        generated.update(frame)
    if hashes["reference"] != generated.hexdigest():
        raise ValueError("reference does not match the deterministic DSD test vector")

    record = {
        "schema": EVIDENCE_SCHEMA,
        "device_sha256": args.device_sha256,
        "host_build_sha256": args.host_build_sha256,
        "backend": "native-usb",
        "source_format": args.source_format,
        "transport_format": args.outgoing_format,
        "wire_formats": formats,
        "dsd_rate_hz": args.dsd_rate,
        "transport_frame_rate_hz": wire_frame_rate(args.dsd_rate, args.outgoing_format),
        "channels": args.channels,
        "canonical_frames": frames,
        "transport_configuration_sha256": digest_record(args.transport_configuration),
        "tested_at_epoch_seconds": int(tested_at.timestamp()),
        "capture_method": args.capture_method,
        "normalized_sha256": hashes,
        "provenance_sha256": digest_record(args.provenance),
    }
    payload = (json.dumps(record, sort_keys=True, separators=(",", ":")) + "\n").encode("ascii")
    result = subprocess.run(["openssl", "dgst", "-sha256", "-sign", args.private_key],
                            input=payload, stdout=subprocess.PIPE, check=False)
    if result.returncode or not 1 <= len(result.stdout) <= 1024:
        raise ValueError("OpenSSL could not sign the DSD evidence")
    with args.output.open("xb") as report:
        report.write(payload)
    try:
        with args.output.with_suffix(".sig").open("xb") as signature:
            signature.write(result.stdout)
    except OSError:
        args.output.unlink()
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="operation", required=True)
    make = commands.add_parser("generate", help="write a deterministic canonical payload or DSF fixture")
    check = commands.add_parser("compare", help="validate packing and compare the complete DSD payload")
    sign = commands.add_parser("attest", help="sign a lab record using independent digital DSD capture")
    for command in (make, check, sign):
        command.add_argument("--dsd-rate", type=int, choices=DSD_RATES, required=True, help="original bit rate per channel")
        command.add_argument("--channels", type=int, choices=range(1, 33), required=True, metavar="1–32")
    make.add_argument("output")
    make.add_argument("--container", choices=("dsd-msb", "dsf"), default="dsd-msb")
    make.add_argument("--frames", type=int, default=262_144, help="count of canonical 16-bit DSD groups per channel")
    check.add_argument("reference")
    check.add_argument("capture")
    check.add_argument("--reference-format", choices=FORMATS, default="dsd-msb")
    check.add_argument("--capture-format", choices=FORMATS, required=True)
    for stage in ("reference", "decoder", "outgoing", "capture"):
        sign.add_argument(stage, type=Path)
    sign.add_argument("--source-format", choices=("dsf", "dff", "dst"), required=True)
    sign.add_argument("--outgoing-format", choices=TRANSPORTS, required=True)
    sign.add_argument("--capture-format", choices=FORMATS, required=True)
    sign.add_argument("--capture-method", choices=DIGITAL_CAPTURE_METHODS, required=True)
    sign.add_argument("--device-sha256", required=True)
    sign.add_argument("--host-build-sha256", required=True)
    sign.add_argument("--transport-configuration", type=Path, required=True)
    sign.add_argument("--provenance", type=Path, required=True)
    sign.add_argument("--tested-at-utc", required=True)
    sign.add_argument("--private-key", type=Path, required=True, help="lab signing key kept outside the repository")
    sign.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.operation == "generate":
            generate(args.output, args.dsd_rate, args.channels, args.frames, args.container)
            return 0
        if args.operation == "attest":
            attest(args)
            return 0
        for fmt in (args.reference_format, args.capture_format):
            wire_frame_rate(args.dsd_rate, fmt)
        result = compare(args.reference, args.reference_format, args.capture, args.capture_format, args.channels)
        result.update({
            "dsd_rate_hz": args.dsd_rate,
            "capture_format": args.capture_format,
            "capture_frame_rate_hz": wire_frame_rate(args.dsd_rate, args.capture_format),
            "channels": args.channels,
        })
        print(json.dumps(result, indent=2, sort_keys=True))
        return 0 if result["payload_identical"] else 1
    except (OSError, ValueError) as error:
        parser.exit(2, f"{error}\n")


if __name__ == "__main__":
    sys.exit(main())
