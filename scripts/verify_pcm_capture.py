#!/usr/bin/env python3
"""Generate and compare raw PCM for authorized offline diagnostics. Never opens an audio device."""

import argparse
import datetime
import hashlib
import json
import math
import struct
import sys

FORMATS = {"s16le": 2, "s24le": 3, "s32le": 4, "f32le": 4}
RATES = (44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 705600, 768000)


def encode(samples, fmt):
    width = FORMATS[fmt]
    for sample in samples:
        if fmt == "f32le":
            value = sample / 2147483648
            encoded = struct.pack("<f", value)
            if struct.unpack("<f", encoded)[0] != value:
                raise ValueError("sample is inexact in float PCM")
            yield encoded
        else:
            shift = (4 - width) * 8
            if sample & ((1 << shift) - 1):
                raise ValueError("sample is inexact at the requested width")
            yield (sample >> shift).to_bytes(width, "little", signed=True)


def vector(frames, channels, valid_bits):
    # Distinct deterministic channel patterns exercise sign and low-order bits.
    for frame in range(frames):
        for channel in range(channels):
            value = (frame * 0x9E3779B9 + (channel + 1) * 0x85EBCA6B) & 0xFFFFFFFF
            value ^= value >> 16
            if value >= 0x80000000:
                value -= 0x100000000
            yield value >> (32 - valid_bits) << (32 - valid_bits)


def canonical_block(stream, fmt, channels):
    width = FORMATS[fmt]
    frame_bytes = width * channels
    block = stream.read(frame_bytes * 4096)
    if len(block) % frame_bytes:
        raise ValueError("capture has an incomplete PCM frame")
    if fmt == "s32le":
        return block
    canonical = bytearray(len(block) // width * 4)
    view = memoryview(block)
    for index in range(0, len(block), width):
        if fmt == "f32le":
            floating = struct.unpack_from("<f", block, index)[0]
            if not math.isfinite(floating) or not -1.0 <= floating < 1.0:
                raise ValueError("invalid float PCM")
            sample = int(floating * 2147483648)
            if sample / 2147483648 != floating:
                raise ValueError("float PCM has no exact integer representation")
        else:
            sample = int.from_bytes(view[index:index + width], "little", signed=True) << ((4 - width) * 8)
        struct.pack_into("<i", canonical, index // width * 4, sample)
    return canonical


def compare(reference, reference_format, capture, capture_format, channels):
    reference_hash = hashlib.sha256()
    capture_hash = hashlib.sha256()
    reference_samples = capture_samples = 0
    mismatch = None
    with open(reference, "rb") as expected, open(capture, "rb") as actual:
        while True:
            a = canonical_block(expected, reference_format, channels)
            b = canonical_block(actual, capture_format, channels)
            if not a and not b:
                break
            if mismatch is None and a != b:
                offset = next((i for i in range(0, min(len(a), len(b)), 4) if a[i:i + 4] != b[i:i + 4]),
                              min(len(a), len(b)))
                sample_index = reference_samples + offset // 4
                mismatch = {"frame": sample_index // channels, "channel": sample_index % channels}
            reference_hash.update(a)
            capture_hash.update(b)
            reference_samples += len(a) // 4
            capture_samples += len(b) // 4
    if not reference_samples:
        raise ValueError("reference PCM is empty")
    return {"samples_identical": mismatch is None, "first_mismatch": mismatch,
            "reference_frames": reference_samples // channels, "capture_frames": capture_samples // channels,
            "reference_normalized_sha256": reference_hash.hexdigest(), "capture_normalized_sha256": capture_hash.hexdigest()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="operation", required=True)
    generate = commands.add_parser("generate", help="write deterministic interleaved PCM to a new file")
    check = commands.add_parser("compare", help="compare aligned PCM without trimming, resampling or skipping frames")
    for command in (generate, check):
        command.add_argument("--rate", type=int, choices=RATES, required=True)
        command.add_argument("--channels", type=int, choices=range(1, 33), required=True, metavar="1–32")
        command.add_argument("--valid-bits", type=int, choices=(16, 20, 24, 32), required=True)
    generate.add_argument("output")
    generate.add_argument("--format", choices=FORMATS, required=True)
    generate.add_argument("--frames", type=int, default=4096)
    check.add_argument("reference")
    check.add_argument("capture")
    check.add_argument("--reference-format", choices=FORMATS, required=True)
    check.add_argument("--capture-format", choices=FORMATS, required=True)
    check.add_argument("--capture-stage", choices=("decoder", "outgoing", "digital-loopback"), required=True)
    check.add_argument("--device", required=True, help="record the exact device/model and identifier used")
    check.add_argument("--backend", required=True)
    check.add_argument("--configuration", required=True, help="record firmware, driver, channel mapping, and test setup")
    args = parser.parse_args()
    try:
        if args.operation == "generate":
            capacity = 24 if args.format == "f32le" else 8 * FORMATS[args.format]
            if not 0 < args.frames <= 10_000_000 or args.valid_bits > capacity:
                raise ValueError("choose a supported format and at most ten million frames")
            with open(args.output, "xb") as out:
                out.writelines(encode(vector(args.frames, args.channels, args.valid_bits), args.format))
            return 0

        result = compare(args.reference, args.reference_format, args.capture, args.capture_format, args.channels)
        result.update({"tested_at_utc": datetime.datetime.now(datetime.timezone.utc).isoformat(),
                       "capture_stage": args.capture_stage, "device": args.device, "backend": args.backend,
                       "configuration": args.configuration, "declared_rate_hz": args.rate,
                       "channels": args.channels, "declared_valid_bits": args.valid_bits,
                       "reference_format": args.reference_format, "capture_format": args.capture_format})
        # An untrusted or analog capture labelled as digital still cannot certify a DAC.
        print(json.dumps(result, indent=2, sort_keys=True))
        return 0 if result["samples_identical"] else 1
    except (OSError, ValueError) as error:
        parser.exit(2, f"{error}\n")


if __name__ == "__main__":
    sys.exit(main())
