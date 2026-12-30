#!/usr/bin/env bash
# The wallpapers in the README's pictures, for your own TV. They are Raycast's (raycast.com/wallpapers), so
# they come from there and not with this repo. Mac only. Then launcher/build.sh and ./install.sh home.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=launcher/private/wallpapers
T="$(mktemp -d)"; trap 'rm -rf "$T"' EXIT
mkdir -p "$OUT"
i=0
for name in cube_mono glaze_1 glaze_2 mono_dark_distortion_1 mono_dark_distortion_2; do
  i=$((i + 1)); to="$OUT/$i-$name.jpg"
  [ ! -f "$to" ] || { echo "Already here: $to"; continue; }
  curl -fsSL -o "$T/$name.heic" "https://misc-assets.raycast.com/wallpapers/$name.heic"
  # Fill 1920x1080, then trim what sticks out.
  w=$(sips -g pixelWidth "$T/$name.heic" | awk 'END{print $2}'); h=$(sips -g pixelHeight "$T/$name.heic" | awk 'END{print $2}')
  if [ $((w * 9)) -ge $((h * 16)) ]; then fit=(--resampleHeight 1080); else fit=(--resampleWidth 1920); fi
  sips -s format jpeg -s formatOptions 90 "${fit[@]}" "$T/$name.heic" --out "$T/$name.jpg" >/dev/null
  sips --cropToHeightWidth 1080 1920 "$T/$name.jpg" --out "$to" >/dev/null
  echo "Saved $to"
done
