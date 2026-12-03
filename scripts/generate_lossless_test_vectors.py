"""Generate independently encoded input for the software-decoder JNI test.

libFLAC is the FLAC reference encoder. Apple's alacconvert is the ALAC
reference encoder, including its original 32-bit mode. ffprobe only demuxes
their output into packets and decoder configuration.
"""
import argparse
import json
from pathlib import Path
import struct
import subprocess
import wave


def generate(directory, flac, alac, probe, ffmpeg):
    directory.mkdir(parents=True, exist_ok=True)
    for bits in (16, 24, 32):
        width = bits // 8
        mask = (1 << bits) - 1
        pcm = b"".join(((frame * 0x12345 + ch * 0x9876543 + (frame << (bits - 12))) & mask)
                       .to_bytes(width, "little") for frame in range(5001) for ch in range(2))
        wav = directory / f"{bits}.wav"
        with wave.open(str(wav), "wb") as buffer:
            buffer.setparams((2, width, 48000, 0, "NONE", "uncompressed"))
            buffer.writeframes(pcm)
        for kind, path in (("flac", directory / f"{bits}.flac"), ("alac", directory / f"{bits}.caf")):
            if path.exists():
                path.unlink()
            command = [flac, "--silent", "--output-name", str(path), str(wav)] if kind == "flac" else [alac, str(wav), str(path)]
            subprocess.run(command, check=True)
            if kind == "alac":
                subprocess.run([ffmpeg, "-v", "error", "-y", "-i", str(path), "-map", "0:a:0",
                                "-c:a", "copy", str(path.with_suffix(".m4a"))], check=True)
            result = json.loads(subprocess.check_output([probe, "-v", "error", "-select_streams", "a:0",
                "-show_data", "-show_entries", "stream=extradata,bits_per_raw_sample:packet=pos,size",
                "-of", "json", str(path)]))
            stream = result["streams"][0]
            assert int(stream["bits_per_raw_sample"]) == bits, stream
            config = bytes.fromhex("".join(line.split(": ", 1)[1].split("  ", 1)[0]
                                          for line in stream["extradata"].strip().splitlines()))
            data = path.read_bytes()
            prefix = directory / f"{kind}-{bits}"
            prefix.with_suffix(".pcm").write_bytes(pcm)
            prefix.with_suffix(".cfg").write_bytes(config if kind == "flac" else config[12:36])
            with prefix.with_suffix(".packets").open("wb") as packets:
                for packet in result["packets"]:
                    start, size = int(packet["pos"]), int(packet["size"])
                    packets.write(struct.pack(">I", size) + data[start:start + size])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=Path)
    parser.add_argument("--flac", default="flac")
    parser.add_argument("--alac", default="alacconvert")
    parser.add_argument("--ffprobe", default="ffprobe")
    parser.add_argument("--ffmpeg", default="ffmpeg")
    args = parser.parse_args()
    generate(args.directory, args.flac, args.alac, args.ffprobe, args.ffmpeg)
