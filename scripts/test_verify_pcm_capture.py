"""Offline fixture tests. No physical playback or capture takes place."""

import datetime
import hashlib
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import verify_pcm_capture as capture


class CaptureEvidenceTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.directory = Path(directory.name)

    def write(self, name, samples, fmt="s24le"):
        path = self.directory / name
        with path.open("wb") as output:
            output.writelines(capture.encode(samples, fmt))
        return path

    def test_normalization_preserves_lower_bits_and_rejects_channel_swaps_or_missing_frames(self):
        expected = list(capture.vector(64, 2, 24))
        reference = self.write("reference.raw", expected)
        widened = self.write("widened.raw", expected, "s32le")
        result = capture.compare(reference, "s24le", widened, "s32le", 2)
        self.assertTrue(result["samples_identical"])
        for name, changed in (
            ("swap", [v for index in range(0, len(expected), 2) for v in reversed(expected[index:index + 2])]),
            ("drop", expected[:30] + expected[32:]),
            ("duplicate", expected[:30] + expected[28:]),
            ("low-bit", expected[:31] + [expected[31] ^ 256] + expected[32:]),
        ):
            altered = self.write(f"{name}.raw", changed)
            self.assertFalse(capture.compare(reference, "s24le", altered, "s24le", 2)["samples_identical"])

    def test_signed_payload_requires_all_four_deterministic_traces(self):
        expected = list(capture.vector(4096, 2, 24))
        reference = self.write("reference.raw", expected)
        decoder = self.write("decoder.raw", expected, "f32le")
        outgoing = self.write("outgoing.raw", expected, "s32le")
        captured = self.write("captured.raw", expected)
        provenance = self.directory / "provenance"
        provenance.write_text("fixture metadata only")
        config = self.directory / "config"
        config.write_text("fixture transport configuration")
        key = self.directory / "fixture-key.pem"
        public = self.directory / "fixture-pub.pem"
        subprocess.run(["openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", key], check=True)
        subprocess.run(["openssl", "pkey", "-in", key, "-pubout", "-out", public], check=True, capture_output=True)
        output = self.directory / "fixture.evidence"
        arguments = [
            sys.executable, capture.__file__, "attest", str(reference), str(decoder), str(outgoing), str(captured),
            "--rate", "192000", "--valid-bits", "24", "--channels", "2", "--reference-format", "s24le",
            "--decoder-format", "f32le", "--outgoing-format", "s32le", "--capture-format", "s24le",
            "--backend", "native-usb", "--capture-method", "digital-loopback", "--device-sha256", "1"*64,
            "--host-build-sha256", "2"*64, "--transport-configuration", str(config),
            "--tested-at-utc", datetime.datetime.now(datetime.timezone.utc).isoformat(),
            "--provenance", str(provenance), "--private-key", str(key), "--output", str(output),
        ]
        subprocess.run(arguments, check=True, capture_output=True)
        signature = output.with_suffix(".sig")
        subprocess.run(["openssl", "dgst", "-sha256", "-verify", public, "-signature", signature, output],
                       check=True, capture_output=True)
        lines = output.read_text().splitlines()
        self.assertEqual(lines[1:4], ["1"*64, "2"*64, "native-usb"])
        self.assertEqual(lines[8], hashlib.sha256(config.read_bytes()).hexdigest())
        self.assertEqual(len(set(lines[12:16])), 1)
        output.unlink()
        signature.unlink()
        decoder.write_bytes(decoder.read_bytes()[:-8])
        result = subprocess.run(arguments, capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(output.exists())
        self.assertFalse(signature.exists())


if __name__ == "__main__":
    unittest.main()
