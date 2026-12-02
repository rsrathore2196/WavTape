#!/usr/bin/env python3
"""Generate and compare raw PCM for authorized offline diagnostics. Never opens an audio device."""

import argparse
import datetime
import hashlib
import json
import math
import re
import struct
import subprocess
import sys
from pathlib import Path

FORMATS = {"s16le": 2, "s24le": 3, "s32le": 4, "f32le": 4, "f32le-media3": 4}
RATES = (44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000, 705600, 768000)
EVIDENCE_VERSION = "WAVTAPE-PCM-EVIDENCE-1"
EVIDENCE_BACKENDS = ("native-usb", "aaudio-exclusive", "android-bit-perfect")
DIGITAL_CAPTURE_METHODS = ("digital-loopback", "manufacturer-digital-comparator")
MIN_EVIDENCE_FRAMES = 4096
MAX_VECTOR_FRAMES = 10_000_000


def encode(samples, fmt):
    width = FORMATS[fmt]
    for sample in samples:
        if fmt.startswith("f32le"):
            if sample & 255:
                raise ValueError("float PCM evidence is limited to 24-bit integers")
            peak = 2147483647 if fmt == "f32le-media3" else 2147483648
            value = sample / peak
            encoded = struct.pack("<f", value)
            if fmt == "f32le" and struct.unpack("<f", encoded)[0] != value:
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
        if fmt.startswith("f32le"):
            floating = struct.unpack_from("<f", block, index)[0]
            if not math.isfinite(floating) or not -1.0 <= floating < 1.0:
                raise ValueError("invalid float PCM")
            peak = 2147483647 if fmt == "f32le-media3" else 2147483648
            sample = round(floating * peak / 256) << 8
            if (not -2147483648 <= sample <= 2147483392 or
                    struct.pack("<f", sample / peak) != view[index:index + width] and floating != 0.0):
                raise ValueError("float PCM does not encode an exact 24-bit integer")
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


def configuration_fields(parser):
    parser.add_argument("--rate", type=int, choices=RATES, required=True)
    parser.add_argument("--channels", type=int, choices=range(1, 33), required=True, metavar="1–32")
    parser.add_argument("--valid-bits", type=int, choices=(16, 20, 24, 32), required=True)


def deterministic_digest(frames, channels, valid_bits):
    digest = hashlib.sha256()
    for sample in vector(frames, channels, valid_bits):
        digest.update(struct.pack("<i", sample))
    return digest.hexdigest()


def digest_record(path):
    with path.open("rb") as record:
        data = record.read(65_537)
    if not data.strip() or len(data) > 65_536:
        raise ValueError(f"expected nonempty diagnostic metadata under 64 KiB: {path.name}")
    return hashlib.sha256(data).hexdigest()


def attest(args):
    """Sign only matching lab traces. The signing operator establishes capture provenance."""
    for identity in (args.device_sha256, args.host_build_sha256):
        if re.fullmatch(r"[a-f0-9]{64}", identity) is None:
            raise ValueError("expected lowercase SHA-256 device and host identifiers")
    tested_at = datetime.datetime.fromisoformat(args.tested_at_utc.replace("Z", "+00:00"))
    now = datetime.datetime.now(datetime.timezone.utc)
    if tested_at.utcoffset() != datetime.timedelta(0) or not 0 < tested_at.timestamp() <= now.timestamp():
        raise ValueError("expected a valid nonfuture UTC capture timestamp")
    if args.output.suffix != ".evidence":
        raise ValueError("use a .evidence suffix for the signed record")
    capacity = 24 if args.outgoing_format.startswith("f32le") else 8 * FORMATS[args.outgoing_format]
    if args.valid_bits > capacity:
        raise ValueError("declared precision exceeds the negotiated outgoing format")
    results = []
    for trace, fmt in ((args.decoder, args.decoder_format), (args.outgoing, args.outgoing_format),
                       (args.capture, args.capture_format)):
        result = compare(args.reference, args.reference_format, trace, fmt, args.channels)
        if not result["samples_identical"]:
            raise ValueError(f"trace differs from the reference: {trace.name} at {result['first_mismatch']}")
        results.append(result)
    frames = results[0]["reference_frames"]
    if not MIN_EVIDENCE_FRAMES <= frames <= MAX_VECTOR_FRAMES:
        raise ValueError(f"evidence requires {MIN_EVIDENCE_FRAMES} to {MAX_VECTOR_FRAMES} frames")
    reference = deterministic_digest(frames, args.channels, args.valid_bits)
    if any(result["reference_normalized_sha256"] != reference for result in results):
        raise ValueError("reference does not match the deterministic test vector")
    payload = "\n".join(str(field) for field in (
        EVIDENCE_VERSION, args.device_sha256, args.host_build_sha256, args.backend,
        args.outgoing_format.removesuffix("-media3"), args.rate, args.valid_bits, args.channels,
        digest_record(args.transport_configuration),
        int(tested_at.timestamp()), frames, args.capture_method, reference,
        *(result["capture_normalized_sha256"] for result in results), digest_record(args.provenance),
    )).encode("ascii") + b"\n"
    result = subprocess.run(["openssl", "dgst", "-sha256", "-sign", args.private_key],
                            input=payload, stdout=subprocess.PIPE, check=False)
    if result.returncode or not 1 <= len(result.stdout) <= 1024:
        raise ValueError("OpenSSL could not sign the evidence")
    with args.output.open("xb") as record:
        record.write(payload)
    try:
        with args.output.with_suffix(".sig").open("xb") as signature:
            signature.write(result.stdout)
    except OSError:
        args.output.unlink()
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="operation", required=True)
    generate = commands.add_parser("generate", help="write deterministic interleaved PCM to a new file")
    check = commands.add_parser("compare", help="compare aligned PCM without trimming, resampling or skipping frames")
    sign = commands.add_parser("attest", help="sign an authorized, independently captured digital PCM result")
    for command in (generate, check, sign):
        configuration_fields(command)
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
    for trace in ("reference", "decoder", "outgoing", "capture"):
        sign.add_argument(trace, type=Path)
        sign.add_argument(f"--{trace}-format", choices=FORMATS, required=True)
    sign.add_argument("--backend", choices=EVIDENCE_BACKENDS, required=True)
    sign.add_argument("--capture-method", choices=DIGITAL_CAPTURE_METHODS, required=True)
    sign.add_argument("--device-sha256", required=True)
    sign.add_argument("--host-build-sha256", required=True)
    sign.add_argument("--tested-at-utc", required=True, help="actual measurement time, such as 2026-12-02T16:00:00Z")
    sign.add_argument("--transport-configuration", type=Path, required=True)
    sign.add_argument("--provenance", type=Path, required=True)
    sign.add_argument("--private-key", type=Path, required=True, help="lab signing key; keep it outside the repository")
    sign.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.operation == "generate":
            capacity = 24 if args.format.startswith("f32le") else 8 * FORMATS[args.format]
            if not 0 < args.frames <= MAX_VECTOR_FRAMES or args.valid_bits > capacity:
                raise ValueError("choose a supported format and at most ten million frames")
            with open(args.output, "xb") as out:
                out.writelines(encode(vector(args.frames, args.channels, args.valid_bits), args.format))
            return 0

        if args.operation == "attest":
            attest(args)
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
