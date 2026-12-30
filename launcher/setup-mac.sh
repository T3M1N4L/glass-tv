#!/usr/bin/env bash
# Gets what launcher/build.sh needs on a Mac, with Homebrew.
set -euo pipefail
brew install openjdk@17 webp jpeg-turbo harfbuzz
brew install --cask android-commandlinetools
# Installing these means accepting Google's Android SDK licence.
yes | JAVA_HOME=/opt/homebrew/opt/openjdk@17 sdkmanager --sdk_root=/opt/homebrew/share/android-commandlinetools \
  "platforms;android-34" "build-tools;34.0.0" "cmdline-tools;latest" "platform-tools" >/dev/null
echo "Ready. For the faster glass in Rust, run launcher/native/build.sh and it says what's missing."
