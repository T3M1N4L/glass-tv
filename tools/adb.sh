# Finds adb, or gets it. Sets $ADB.
for ADB in "${ADB_BIN:-}" "${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}/platform-tools/adb" "$(command -v adb || true)"; do
  [ -n "$ADB" ] && [ -x "$ADB" ] && break
  ADB=
done
if [ -z "$ADB" ]; then
  echo "Getting adb, which talks to the TV..."
  if command -v brew >/dev/null; then brew install --cask android-platform-tools
  elif command -v apk >/dev/null; then apk add android-tools
  elif command -v apt-get >/dev/null; then sudo apt-get install -y adb
  else echo "Install adb first: https://developer.android.com/tools/releases/platform-tools" >&2; exit 1; fi
  ADB="$(command -v adb)"
fi

