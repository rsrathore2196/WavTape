"""Synthetic offline diagnostics fixtures. No playback or physical capture."""

import datetime
import json
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import verify_dsd_capture as capture


class DsdCaptureTest(unittest.TestCase):
    def setUp(self):
        workspace = tempfile.TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.directory = Path(workspace.name)

    def write(self, name, contents):
        path = self.directory / name
        path.write_bytes(contents)
        return path

    @staticmethod
    def dop(samples, channels, width=3, marker=0x05):
        wire = bytearray()
        for i in range(0, len(samples), channels * 2):
            for channel in range(channels):
                j = i + channel * 2
                if width == 4:
                    wire.append(0)
                wire.extend((samples[j + 1], samples[j], marker))
            marker ^= 0xff
        return bytes(wire)

    @staticmethod
    def native(samples, channels):
        frame_bytes = channels * 2
        return b"".join(
            samples[i + c:i + c + 2] + samples[i + frame_bytes + c:i + frame_bytes + c + 2]
            for i in range(0, len(samples), frame_bytes * 2)
            for c in range(0, frame_bytes, 2)
        )

    def test_canonical_payload_matches_known_little_endian_dop_and_native_frames(self):
        reference = self.write("reference.raw", bytes.fromhex("1234 5678 90ab cdef"))
        for name, wire in (
            ("dop24le", "341205 785605 ab90fa efcdfa"),
            ("dop32le", "00341205 00785605 00ab90fa 00efcdfa"),
            ("native-dsd32be", "123490ab 5678cdef"),
        ):
            with self.subTest(name=name):
                actual = self.write(f"{name}.raw", bytes.fromhex(wire))
                result = capture.compare(reference, "dsd-msb", actual, name, 2)
                self.assertTrue(result["payload_identical"])
                self.assertEqual(result["reference_normalized_sha256"], result["capture_normalized_sha256"])

    def test_checks_markers_and_alignment_across_block_boundaries(self):
        reference = b"".join(capture.vector(4099, 1))
        originals = self.write("reference.raw", reference)
        outgoing = self.dop(reference, 1, width=4, marker=0xfa)
        self.assertTrue(capture.compare(originals, "dsd-msb", self.write("ok.raw", outgoing), "dop32le", 1)
                        ["payload_identical"])
        for index, value in ((4096 * 4 + 3, 0x05), (8, 1)):
            corrupt = bytearray(outgoing)
            corrupt[index] = value
            with self.assertRaises(ValueError):
                capture.compare(originals, "dsd-msb", self.write("bad.raw", corrupt), "dop32le", 1)
        with self.assertRaisesRegex(ValueError, "incomplete"):
            capture.compare(originals, "dsd-msb", self.write("partial.raw", outgoing[:-1]), "dop32le", 1)

    def test_reports_bit_damage_channel_swaps_and_an_extra_or_missing_frame(self):
        data = b"".join(capture.vector(16, 2))
        reference = self.write("reference.raw", data)
        damaged = bytearray(data)
        damaged[7] ^= 0x02
        result = capture.compare(reference, "dsd-msb", self.write("damaged.raw", damaged), "dsd-msb", 2)
        self.assertEqual(result["first_mismatch"], {"frame": 1, "channel": 1, "bit_in_frame": 14})
        swapped = b"".join(data[i+2:i+4] + data[i:i+2] for i in range(0, len(data), 4))
        skipped = data[:12] + data[16:]
        repeated = data[:12] + data[8:]
        for name, changed, frames in (("swap", swapped, 16), ("drop", skipped, 15), ("duplicate", repeated, 17)):
            result = capture.compare(reference, "dsd-msb", self.write(f"{name}.raw", changed), "dsd-msb", 2)
            self.assertFalse(result["payload_identical"])
            self.assertEqual(frames, result["capture_frames"])

    def test_dsf_fixture_preserves_reference_and_has_bounded_silence_padding(self):
        frames = 2050
        file = self.directory / "reference.dsf"
        capture.generate(file, 2_822_400, 2, frames, "dsf")
        dsf = file.read_bytes()
        self.assertEqual(struct.unpack_from("<4sQQQ", dsf), (b"DSD ", 28, len(dsf), 0))
        self.assertEqual(struct.unpack_from("<4sQ6IQ2I", dsf, 28),
                         (b"fmt ", 52, 1, 0, 2, 2, 2_822_400, 8, frames * 16, 4096, 0))
        reference = b"".join(capture.vector(frames, 2))
        for c in range(2):
            planar = b"".join(reference[i+c*2:i+c*2+2] for i in range(0, len(reference), 4))
            first = dsf[92+c*4096:92+(c+1)*4096]
            second = dsf[92+(2+c)*4096:92+(3+c)*4096]
            self.assertEqual(first + second[:4], planar)
            self.assertEqual(second[4:], b"\x69" * 4092)

    def test_attestation_is_transport_specific_and_cannot_sign_corrupt_digital_capture(self):
        contents = b"".join(capture.vector(4096, 2))
        reference = self.write("reference.raw", contents)
        decoder = self.write("decoder.raw", contents)
        outgoing = self.write("outgoing.raw", self.dop(contents, 2))
        digital = self.write("digital.raw", self.native(contents, 2))
        settings = self.write("settings", b"synthetic format negotiation fixture")
        provenance = self.write("provenance", b"synthetic testing only")
        secret = self.directory / "lab-test-key.pem"
        public = self.directory / "lab-test-pub.pem"
        subprocess.run(["openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", secret], check=True)
        subprocess.run(["openssl", "pkey", "-in", secret, "-pubout", "-out", public], check=True, capture_output=True)
        output = self.directory / "fixture.dsd-evidence"
        arguments = [
            sys.executable, capture.__file__, "attest", str(reference), str(decoder), str(outgoing), str(digital),
            "--dsd-rate", "5644800", "--channels", "2", "--outgoing-format", "dop24le",
            "--capture-format", "native-dsd32be", "--source-format", "dsf",
            "--capture-method", "digital-loopback", "--device-sha256", "1"*64, "--host-build-sha256", "2"*64,
            "--transport-configuration", str(settings), "--provenance", str(provenance),
            "--tested-at-utc", datetime.datetime.now(datetime.timezone.utc).isoformat(),
            "--private-key", str(secret), "--output", str(output),
        ]
        subprocess.run(arguments, check=True, capture_output=True)
        signature = output.with_suffix(".sig")
        subprocess.run(["openssl", "dgst", "-sha256", "-verify", public, "-signature", signature, output],
                       check=True, capture_output=True)
        result = json.loads(output.read_text())
        self.assertEqual(result["schema"], "WAVTAPE-DSD-EVIDENCE-1")
        self.assertEqual(result["dsd_rate_hz"], 5_644_800)
        self.assertEqual(result["transport_frame_rate_hz"], 352_800)
        self.assertEqual(result["wire_formats"]["capture"], "native-dsd32be")
        self.assertEqual(len(set(result["normalized_sha256"].values())), 1)
        output.unlink()
        signature.unlink()
        digital.write_bytes(digital.read_bytes()[8:])
        rejected = subprocess.run(arguments, capture_output=True)
        self.assertEqual(rejected.returncode, 2)
        self.assertFalse(output.exists())
        self.assertFalse(signature.exists())

    def test_high_carrier_rates_do_not_confuse_the_recording_rate(self):
        self.assertEqual(capture.wire_frame_rate(11_289_600, "dop32le"), 705_600)
        self.assertEqual(capture.wire_frame_rate(22_579_200, "native-dsd32be"), 705_600)
        self.assertEqual(capture.wire_frame_rate(22_579_200, "dop24le"), 1_411_200)
        self.assertEqual(capture.wire_frame_rate(45_158_400, "native-dsd32le"), 1_411_200)
        self.assertEqual(capture.wire_frame_rate(45_158_400, "dop32le"), 2_822_400)


if __name__ == "__main__":
    unittest.main()
