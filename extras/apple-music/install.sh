#!/usr/bin/env bash
# Builds Apple Music for the TV (https://github.com/megarohas/apple-music-android-tv, MIT)
# with now-playing.patch, and installs it over adb.
#
#   ./install.sh           build and install (TV: $ANDROID_SERIAL, or the only one connected)
#   ./install.sh --build   build only
set -euo pipefail
cd "$(dirname "$0")"

REPO=https://github.com/megarohas/apple-music-android-tv.git
COMMIT=764ee1527677607aeeadb8ace1ca5454c00aa199   # version 1.0.9
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
ADB="$SDK/platform-tools/adb"
APK=build/build/amtv.apk

fail() { echo "$*" >&2; exit 1; }

case "${1:-}" in
  ""|--build) ;;
  *) fail "usage: ./install.sh [--build]" ;;
esac

# Pick the TV first, so a missing one is noticed before the build.
if [ "${1:-}" != --build ]; then
  TV="${ANDROID_SERIAL:-}"
  if [ -z "$TV" ]; then
    TV="$("$ADB" devices | awk -F'\t' '$2 == "device" { print $1 }')"
    [ -n "$TV" ] || fail "No TV connected. Run: adb connect <tv address>:5555"
    [ "$(wc -l <<< "$TV")" -eq 1 ] || fail "More than one device connected. Set ANDROID_SERIAL to the TV's."
  fi
fi

# A fresh copy of the source every time, with our changes on top.
rm -rf build
git clone --quiet "$REPO" build
git -C build checkout --quiet --detach "$COMMIT"
git -C build apply ../now-playing.patch

# Your own signing key, made once. Keep it: Android only updates an app signed with the same key.
# The Makefile expects this alias and password.
if [ ! -f signing.keystore ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore signing.keystore -storetype PKCS12 -alias tvhome \
    -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=TV Home"
fi

make -C build SDK="$SDK" BT="$SDK/build-tools/34.0.0" PLATFORM="$SDK/platforms/android-34/android.jar" \
  KEYSTORE=../signing.keystore JAVA_HOME="$JAVA_HOME"
echo "Built $PWD/$APK"
[ "${1:-}" != --build ] || exit 0

"$ADB" -s "$TV" install -r "$APK"
# Compile it ahead of time, so it starts faster.
"$ADB" -s "$TV" shell cmd package compile -m speed -f com.megarohas.amtv
