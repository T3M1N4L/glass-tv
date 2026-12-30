#!/usr/bin/env bash
# Builds the launcher APK with the bare SDK tools, no Gradle. Then ./install.sh home installs it.
# Needs JDK 17 and the Android SDK, once:  launcher/setup-mac.sh
#
# launcher/private/ is yours and git ignores it: fonts/ and symbols/ (tools/apple-look.swift), icons/<package>.png
# (5:3, or square for an iPhone icon), wallpapers/ (16:9, instead of the ones here) and config.xml (your app order).
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
BT="$SDK/build-tools/34.0.0"
JAR="$SDK/platforms/android-34/android.jar"
B=build

rm -rf "$B" && mkdir -p "$B/gen" "$B/classes" "$B/dex"

# Everything the app reads as is, squeezed without losing anything, where the tools are installed
# (brew install webp jpeg-turbo harfbuzz). The PNGs become WebP inside; Android goes by content, not name.
cp -R assets "$B/assets"
cp -R res "$B/res"
cp -R licenses "$B/assets/licenses"
# --public: nothing from private/, for an APK that others can have.
MINE=private; [ "${1:-}" != "--public" ] || MINE=none
[ -d "$MINE/fonts" ] && cp -R "$MINE/fonts" "$B/assets/" || cp -R fallback/fonts "$B/assets/"
for d in symbols icons; do [ ! -d "$MINE/$d" ] || cp -R "$MINE/$d" "$B/assets/"; done
[ -z "$(ls "$MINE/wallpapers" 2>/dev/null)" ] || { rm -r "$B/assets/wallpapers"; cp -R "$MINE/wallpapers" "$B/assets/"; }
[ ! -f "$MINE/config.xml" ] || cp "$MINE/config.xml" "$B/res/values/config.xml"
if command -v cwebp >/dev/null; then
  for f in "$B"/assets/{icons,symbols,wallpapers}/*.png; do
    [ -f "$f" ] && cwebp -quiet -lossless -z 9 -exact "$f" -o "$f.tmp" && if [ "$(wc -c < "$f.tmp")" -lt "$(wc -c < "$f")" ]; then mv "$f.tmp" "$f"; else rm "$f.tmp"; fi
  done
fi
if command -v jpegtran >/dev/null; then
  for f in "$B"/assets/wallpapers/*.jpg; do jpegtran -copy none -optimize -progressive "$f" > "$f.tmp" && mv "$f.tmp" "$f"; done
fi
# San Francisco keeps every character, weight and width. Only GRAD goes, a hidden setting nothing here
# uses, and it takes a third of the file with it.
if [ -f "$B/assets/fonts/SF.ttf" ] && command -v hb-subset >/dev/null; then
  hb-subset "$MINE/fonts/SF.ttf" -o "$B/assets/fonts/SF.ttf" '--unicodes=*' '--gids=*' '--layout-features=*' '--layout-scripts=*' \
    --name-IDs=0-6,13,14 --notdef-outline --optimize --instance=GRAD=400
fi

"$BT/aapt2" compile --dir "$B/res" -o "$B/res.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$JAR" --manifest AndroidManifest.xml -A "$B/assets" -0 .ttf --java "$B/gen" --proguard "$B/manifest.pro" \
  --min-sdk-version 30 --target-sdk-version 30 "$B/res.zip"
javac -nowarn -Xlint:-options --release 11 -classpath "$JAR" -d "$B/classes" \
  $(find src "$B/gen" -name '*.java')
# R8 leaves out code that's never reached and tightens the rest.
java -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 --release --min-api 30 --lib "$JAR" --pg-conf keep.pro --pg-conf "$B/manifest.pro" \
  --output "$B/dex" $(find "$B/classes" -name '*.class')
cp "$B/base.apk" "$B/unsigned.apk"
(cd "$B/dex" && zip -q -9 -u ../unsigned.apk classes.dex)
# The glass in Rust. Without it (no toolchain, or another processor) the Java version is used.
native/build.sh || echo "Building without the Rust glass; the slower Java one will be used." >&2
[ -d native/out/lib ] && (cd native/out && zip -q -0 -r "../../$B/unsigned.apk" lib)   # stored, so it's used in place
"$BT/zipalign" -f -p 4 "$B/unsigned.apk" "$B/aligned.apk"
[ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
  -alias tvhome -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=tvhome" >/dev/null 2>&1
"$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android --out "$B/tvhome.apk" "$B/aligned.apk"
# Android only compiles a home screen ahead of time if it comes with a list of what to compile, whatever
# "cmd package compile" is asked for. Without one it's compiled while running, which is slower and heavier.
PROFGEN="$SDK/cmdline-tools/latest/bin/profgen"
if [ -x "$PROFGEN" ]; then
  printf 'L%s;\nHSPL%s;->**(**)**\n' 'com/mihir/tvhome/**' 'com/mihir/tvhome/**' 'io/nayuki/qrcodegen/**' 'io/nayuki/qrcodegen/**' > "$B/compile.txt"
  "$PROFGEN" bin "$B/compile.txt" -a "$B/tvhome.apk" -o "$B/primary.prof" -om "$B/primary.profm" -pf v0_1_5_s
  (cd "$B" && zip -q -0 tvhome.dm primary.prof)
fi
echo "built $B/tvhome.apk ($(wc -c < "$B/tvhome.apk") bytes)"
