#!/usr/bin/env bash
# Runs the Java that libglass replaced beside it on this computer, through the same native methods the
# launcher calls, and compares pictures, time and memory. Fails if anything is more than 2 levels off.
# parity/java holds that Java as it was: Lens.java whole, and the pixel loops of Scene.java.
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
for t in cargo cc "$JAVA_HOME/bin/javac"; do command -v "$t" >/dev/null || { echo "parity: $t is missing" >&2; exit 1; }; done
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
case "$(uname)" in Darwin) OS=darwin EXT=dylib ;; *) OS=linux EXT=so ;; esac
cc -O2 -shared -fPIC -I "$JAVA_HOME/include" -I "$JAVA_HOME/include/$OS" -I "$JAVA_HOME/libexec/openjdk.jdk/Contents/Home/include" \
  -I "$JAVA_HOME/libexec/openjdk.jdk/Contents/Home/include/$OS" parity/jnigraphics.c -o "$T/libjnigraphics.$EXT"
RUSTFLAGS="-L native=$T -C link-arg=-Wl,-rpath,$T" cargo build --release --lib --features host-jni --target-dir target/parity
"$JAVA_HOME/bin/javac" -nowarn -d "$T/classes" $(find parity/java -name '*.java')
"$JAVA_HOME/bin/java" -Djava.awt.headless=true -Xcheck:jni -cp "$T/classes" com.mihir.tvhome.Parity "$PWD/target/parity/release/libglass.$EXT"
