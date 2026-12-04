#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 3 ]]; then
    echo "Usage: $0 <NDK directory> <build directory> <Android ABI...>" >&2
    exit 2
fi

ndk="$(cd -- "$1" && pwd)"
mkdir -p "$2"
build="$(cd -- "$2" && pwd)"
shift 2
source_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../app/src/main/echo-native" && pwd)"
for bin_dir in "$ndk"/toolchains/llvm/prebuilt/*/bin; do
    [[ -x "$bin_dir/llvm-ar" ]] && break
done
[[ -x "$bin_dir/llvm-ar" ]] || { echo "No Android NDK toolchain under $ndk" >&2; exit 1; }
export CARGO_TARGET_DIR="$build/target"
export CARGO_NET_GIT_FETCH_WITH_CLI=true
cd "$source_dir"

for abi; do
    case "$abi" in
        arm64-v8a) triple=aarch64-linux-android; clang_prefix=$triple ;;
        armeabi-v7a) triple=armv7-linux-androideabi; clang_prefix=armv7a-linux-androideabi ;;
        x86) triple=i686-linux-android; clang_prefix=$triple ;;
        x86_64) triple=x86_64-linux-android; clang_prefix=$triple ;;
        *) echo "Unsupported Echo ABI $abi" >&2; exit 1 ;;
    esac
    key="$(printf '%s' "$triple" | tr 'abcdefghijklmnopqrstuvwxyz-' 'ABCDEFGHIJKLMNOPQRSTUVWXYZ_')"
    linker="$bin_dir/$clang_prefix"24-clang
    [[ -x "$linker" ]] || { echo "No compiler for $abi" >&2; exit 1; }
    env "CARGO_TARGET_${key}_LINKER=$linker" "CC_${triple//-/_}=$linker" \
        "AR_${triple//-/_}=$bin_dir/llvm-ar" \
        "CARGO_TARGET_${key}_RUSTFLAGS=-Clink-arg=-Wl,-z,max-page-size=16384" \
        cargo build --manifest-path "$source_dir/Cargo.toml" --locked --target "$triple" --release
    library="$CARGO_TARGET_DIR/$triple/release/libwavtape_echo.so"
    alignments="$("$bin_dir/llvm-readelf" -lW "$library" | awk '$1 == "LOAD" {print $NF}')"
    [[ -n "$alignments" ]] || { echo "No ELF load segments for $abi" >&2; exit 1; }
    for align in $alignments; do
        (( align >= 16384 )) || { echo "Echo binary for $abi is not 16 KiB aligned" >&2; exit 1; }
    done
    mkdir -p "$build/jni/$abi"
    install -m 755 "$library" "$build/jni/$abi/libwavtape_echo.so"
done
