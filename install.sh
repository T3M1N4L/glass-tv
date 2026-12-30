#!/bin/sh
# Debloats the TV and puts the new home screen on it. Undo with ./undo.sh.
#   ./install.sh             both
#   ./install.sh debloat     only the debloat
#   ./install.sh home        only the home screen
# --keep leaves on, without asking, the parts you might use.
set -eu
cd "$(dirname "$0")"
REPO=T3M1N4L/glass-tv
what="${1:-all}"; [ "$what" != --keep ] || what=all
case "$what" in all|debloat|home) ;; *) sed -n '2,6s/^# *//p' "$0"; exit 1 ;; esac
. tools/connect.sh

if [ "$what" != home ]; then
  also=
  case " $* " in *" --keep "*) ;; *)
    tv "sh $DIR/run.sh ask" | tr -d '\r' > .ask
    while read -r p about <&3; do
      ask "Turn off $about? [y/N]"
      case "$REPLY" in y*|Y*) also="$also $p" ;; esac
    done 3< .ask
    rm -f .ask ;;
  esac
  tv "sh $DIR/run.sh debloat$also"
fi
[ "$what" != debloat ] || exit 0

apk=launcher/build/tvhome.apk
if [ ! -f $apk ]; then
  echo "Downloading the home screen..."
  mkdir -p launcher/build
  curl -fsSL -o $apk "https://github.com/$REPO/releases/latest/download/tvhome.apk" || {
    rm -f $apk; echo "Couldn't. Build it instead with launcher/build.sh, then run this again." >&2; exit 1; }
fi
# The .dm says what Android should compile ahead of time.
if [ -f launcher/build/tvhome.dm ]; then "$ADB" -s "$TV" install-multiple -r $apk launcher/build/tvhome.dm </dev/null
else "$ADB" -s "$TV" install -r $apk </dev/null; fi
tv "sh $DIR/run.sh home"
