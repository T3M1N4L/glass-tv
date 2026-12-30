#!/usr/bin/env bash
# Opens the TV's remote control page on this computer at http://localhost:8088, already paired.
# Uses the wireless debugging connection: a one-time code is handed to the TV over it, so there is
# nothing to type. Any other device can use http://<tv address>:8088 with the code shown on the TV.
set -euo pipefail
cd "$(dirname "$0")/.."
. tools/connect.sh >/dev/null
S="$TV"
"$ADB" -s "$S" forward tcp:8088 tcp:8088 >/dev/null
CODE="$(printf '%06d' $(( $(od -An -N4 -tu4 /dev/urandom) % 1000000 )))"
trap '"$ADB" -s "$S" shell settings delete global tvhome_pair >/dev/null 2>&1' EXIT
"$ADB" -s "$S" shell settings put global tvhome_pair "$CODE"
[ "${1:-}" = "--print" ] && echo "http://localhost:8088/#$CODE" || { command -v open >/dev/null && open "http://localhost:8088/#$CODE" || xdg-open "http://localhost:8088/#$CODE"; }
echo "Remote: http://localhost:8088"
sleep "${WAIT:-12}"
