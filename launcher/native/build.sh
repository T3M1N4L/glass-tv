#!/usr/bin/env bash
# Builds libglass.so for the TV and puts it in launcher/native/out/lib/armeabi-v7a, ready for the APK.
# Needs rustup and an NDK:  sdkmanager "ndk;30.0.16248370"
set -euo pipefail
cd "$(dirname "$0")"
fail() { echo "libglass: $1" >&2; exit 1; }

SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
# armeabi-v7a like armv7-linux-androideabi, but with NEON on, which every TV of the last ten years has.
TARGET=thumbv7neon-linux-androideabi
command -v cargo >/dev/null || fail "cargo is missing. Get it from https://rustup.rs"
[ -d "$(rustc --print sysroot)/lib/rustlib/$TARGET/lib" ] || fail "Rust can't build for the TV yet. Run: rustup target add $TARGET"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/*/ 2>/dev/null | sort -V | tail -1 || true)}"
[ -n "$NDK" ] || fail "no NDK in $SDK/ndk. Run: sdkmanager \"ndk;30.0.16248370\""
BIN="$(ls -d "${NDK%/}"/toolchains/llvm/prebuilt/*/bin 2>/dev/null | head -1 || true)"
CLANG="$BIN/armv7a-linux-androideabi30-clang"
[ -x "$CLANG" ] || fail "no clang for Android 11 in $NDK"

CARGO_TARGET_THUMBV7NEON_LINUX_ANDROIDEABI_LINKER="$CLANG" cargo build --release --lib --target "$TARGET"
OUT=out/lib/armeabi-v7a
mkdir -p "$OUT"
"$BIN/llvm-strip" --strip-unneeded -o "$OUT/libglass.so" "target/$TARGET/release/libglass.so"
[ "$("$BIN/llvm-readelf" --dyn-syms "$OUT/libglass.so" | grep -c ' Java_com_mihir_tvhome_Glass_')" = 9 ] || fail "the library lacks some of Glass's methods"
echo "built launcher/native/$OUT/libglass.so ($(wc -c < "$OUT/libglass.so" | tr -d ' ') bytes)"
