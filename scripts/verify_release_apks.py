#!/usr/bin/env python3
"""Verify the unsigned release APK set and report exact compressed sizes."""

import argparse
import json
import re
import struct
import zipfile
from pathlib import Path


ELF_ABIS = {
    "arm64-v8a": (2, 183),
    "armeabi-v7a": (1, 40),
    "x86": (1, 3),
    "x86_64": (2, 62),
}
ARM_ABIS = {"arm64-v8a", "armeabi-v7a"}
OUTPUTS = ("universal", "arm64-v8a", "armeabi-v7a")
REQUIRED_LIBS = {
    "libwavtape_audio.so", "libwavtape_libusb.so", "libwavtape_dst.so",
    "libwavtape_lossless.so", "libquickjs.so", "libdatastore_shared_counter.so",
    "libandroidx.graphics.path.so",
}
PAGE_SIZE = 16 * 1024


def require(condition, message):
    if not condition:
        raise ValueError(message)


def release_apks(directory):
    metadata = json.loads((directory / "output-metadata.json").read_text(encoding="utf-8"))
    require(metadata["variantName"] == "release", f"{directory}: expected release output")
    apks = {}
    for entry in metadata["elements"]:
        filters = entry["filters"]
        require(not filters or len(filters) == 1 and filters[0]["filterType"] == "ABI",
                f"{directory}: unexpected output filters {filters}")
        abi = filters[0]["value"] if filters else "universal"
        require(abi not in apks, f"{directory}: duplicate {abi} APK")
        apks[abi] = directory / entry["outputFile"]
    require(set(apks) == set(OUTPUTS), f"{directory}: incorrect release output set {list(apks)}")
    require(set(directory.glob("*.apk")) == set(apks.values()),
            f"{directory}: unexpected APK files outside the build output metadata")
    return apks


def check_elf(data, abi, entry_name):
    elf_class, machine = ELF_ABIS[abi]
    require(data[:6] == b"\x7fELF" + bytes((elf_class, 1)) and struct.unpack_from("<H", data, 18)[0] == machine,
            f"{entry_name}: ELF architecture does not match {abi}")
    elf64 = elf_class == 2
    ph_offset = struct.unpack_from("<Q" if elf64 else "<I", data, 32 if elf64 else 28)[0]
    ph_size, ph_count = struct.unpack_from("<HH", data, 54 if elf64 else 42)
    word = "<Q" if elf64 else "<I"
    load_count = 0
    for index in range(ph_count):
        pos = ph_offset + index * ph_size
        if struct.unpack_from("<I", data, pos)[0] != 1:  # PT_LOAD
            continue
        load_count += 1
        offset, address = struct.unpack_from("<QQ" if elf64 else "<II", data, pos + (8 if elf64 else 4))
        alignment = struct.unpack_from(word, data, pos + (48 if elf64 else 28))[0]
        require(alignment >= PAGE_SIZE and (offset - address) % PAGE_SIZE == 0,
                f"{entry_name}: LOAD segment is incompatible with 16 KiB pages")
    require(load_count > 0, f"{entry_name}: missing LOAD segments")


def inspect(apk, expected_abis):
    libs = {}
    sizes = {"apk": apk.stat().st_size, "native": 0, "dex": 0, "resources": 0}
    with zipfile.ZipFile(apk) as archive:
        for entry in archive.infolist():
            name = entry.filename
            if name.startswith("lib/") and name.endswith(".so"):
                _, abi, library = name.split("/")
                require(abi in expected_abis, f"{apk.name}: unexpected native ABI {abi}")
                require(entry.compress_type == zipfile.ZIP_DEFLATED, f"{name}: native library is uncompressed")
                check_elf(archive.read(entry), abi, name)
                libraries = libs.setdefault(abi, {})
                require(library not in libraries, f"{apk.name}: duplicate {name}")
                libraries[library] = (entry.CRC, entry.file_size)
                sizes["native"] += entry.compress_size
            elif re.fullmatch(r"classes(?:\d+)?\.dex", name):
                sizes["dex"] += entry.compress_size
            elif name.startswith(("res/", "assets/")) or name in {"resources.arsc", "AndroidManifest.xml"}:
                sizes["resources"] += entry.compress_size
    require(set(libs) == expected_abis, f"{apk.name}: missing ABIs {expected_abis - set(libs)}")
    for abi, libraries in libs.items():
        require(REQUIRED_LIBS <= libraries.keys(), f"{apk.name}: {abi} missing {REQUIRED_LIBS - libraries.keys()}")
    require(sizes["dex"] > 0 and sizes["resources"] > 0, f"{apk.name}: missing code or resources")
    return sizes, libs


def verify(directory, universal_abis):
    apks = release_apks(directory)
    sizes = {}
    sizes["universal"], universal = inspect(apks["universal"], universal_abis)
    library_names = universal["arm64-v8a"].keys()
    require(all(libraries.keys() == library_names for libraries in universal.values()),
            "Universal must ship the same native libraries for every ABI")
    for abi in OUTPUTS[1:]:
        sizes[abi], libraries = inspect(apks[abi], {abi})
        require(libraries[abi] == universal[abi], f"{abi}: native binaries differ from Universal")
    return sizes


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("release_directory", type=Path, help="Gradle's release APK output directory")
    parser.add_argument("--before", type=Path, help="optional baseline output directory with ARM-only Universal")
    args = parser.parse_args()
    try:
        after = verify(args.release_directory, set(ELF_ABIS))
        before = verify(args.before, ARM_ABIS) if args.before else None
    except (OSError, ValueError, struct.error, zipfile.BadZipFile) as error:
        parser.exit(1, f"Release APK verification failed: {error}\n")

    print("APK\tBuild\tTotal bytes\tNative bytes\tDEX bytes\tResource/asset bytes")
    for abi in OUTPUTS:
        rows = [("before", before[abi]), ("after", after[abi])] if before else [("after", after[abi])]
        for label, sizes in rows:
            print(abi, label, *sizes.values(), sep="\t")


if __name__ == "__main__":
    main()
