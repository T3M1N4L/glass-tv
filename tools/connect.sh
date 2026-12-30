# Finds adb and the TV, and copies tv/ over. The other scripts read this in: tv() runs a command on the TV,
# where the copy is in $DIR.
DIR=/data/local/tmp/glass-tv

. tools/adb.sh

tv() { "$ADB" -s "$TV" shell "$@" </dev/null; }
# The first device that says it's a TV, so a phone plugged into this computer is left alone.
ready() {
  "$ADB" devices | awk -F'\t' '$2 == "device" { print $1 }' | while IFS= read -r d; do
    case ",$("$ADB" -s "$d" shell getprop ro.build.characteristics </dev/null | tr -d '\r')," in *,tv,*) echo "$d"; break ;; esac
  done
}
ask() { printf '%s ' "$1" >&2; read -r REPLY </dev/tty || REPLY=; }

TV="${ANDROID_SERIAL:-$(ready)}"
if [ -z "$TV" ]; then
  # A TV this computer has paired with before announces itself.
  at="$("$ADB" mdns services 2>/dev/null | awk '/_adb-tls-connect/ { print $NF; exit }' || true)"
  if [ -n "$at" ]; then "$ADB" connect "$at" >/dev/null 2>&1 || true; sleep 1; TV="$(ready)"; fi
fi
if [ -z "$TV" ]; then
  cat >&2 <<'HELP'

On the TV: Settings > System > About, press OK on "Android TV OS build" 7 times.
Then Settings > System > Developer options:
  Android 11 and newer: turn on Wireless debugging, open it, choose "Pair device with pairing code".
  Older: turn on USB debugging (or Network debugging).

HELP
  ask "Address shown with the pairing code, like 192.168.1.20:41234 (just the TV's IP if there's no code):"
  case "$REPLY" in
    "") exit 1 ;;
    *:*) pair="$REPLY"; ask "Pairing code:"; "$ADB" pair "$pair" "$REPLY"
         ask "Address on the Wireless debugging screen itself (same IP, another number after the colon):"
         "$ADB" connect "$REPLY" ;;
    *) echo "Choose Allow on the TV." >&2; "$ADB" connect "$REPLY:5555" ;;
  esac
  i=0; while TV="$(ready)"; [ -z "$TV" ] && [ $i -lt 30 ]; do sleep 1; i=$((i + 1)); done
fi
[ -n "$TV" ] || { echo "Couldn't reach the TV. It has to be on, and on the same Wi-Fi." >&2; exit 1; }
echo "Connected to $(tv getprop ro.product.model | tr -d '\r'), Android $(tv getprop ro.build.version.release | tr -d '\r')."
tv "rm -rf $DIR"
"$ADB" -s "$TV" push tv $DIR >/dev/null </dev/null
