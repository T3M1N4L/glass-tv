# Runs on the TV itself. install.sh, undo.sh and phone.py copy this folder over and start it.
#   sh run.sh ask                 what to ask about before a debloat: package, then what it's for
#   sh run.sh debloat [package]   turns off the lists, plus any packages named here
#   sh run.sh home                makes the installed home screen the one the Home button opens
#   sh run.sh undo                puts back everything the other two changed
cd "$(dirname "$0")" || exit 1
ME=com.mihir.tvhome
CHANGED=/data/local/tmp/glass-tv.changed   # outside this folder, which is replaced each time

on() { pm list packages -e --user 0 </dev/null | grep -qx "package:$1"; }
note() { grep -qxF "$1" "$CHANGED" 2>/dev/null || echo "$1" >> "$CHANGED"; }
# set_to global|secure name value: changes a setting, and notes what it was the first time.
set_to() {
  was="$(settings get "$1" "$2" </dev/null)"
  [ "$was" = "$3" ] && return 0
  grep -q "^set $1 $2 " "$CHANGED" 2>/dev/null || echo "set $1 $2 $was" >> "$CHANGED"
  settings put "$1" "$2" "$3" </dev/null
}
off() {
  on "$1" || return 0
  if pm disable-user --user 0 "$1" </dev/null 2>&1 | grep -q disabled-user; then
    note "off $1"; echo "  off   $1"; n=$((n + 1))
    # Android saves this a little later. A TV that restarts before then forgets what was turned off.
    [ $((n % 4)) -ne 0 ] || sleep 8
  else
    echo "  kept  $1 (the TV won't allow it)"
  fi
}
lists() {
  cat lists/google.txt
  make="$(getprop ro.product.manufacturer | tr 'A-Z' 'a-z')"
  [ "$make" = google ] || cat "lists/$make.txt" 2>/dev/null
}
n=0

case "$1" in
ask)
  lists | grep '^?' | while read -r p about; do p="${p#?}"; on "$p" && echo "$p $about"; done
  exit 0 ;;

debloat)
  shift
  lists | sed 's/#.*//' | grep -v '^?' > todo
  for p in "$@"; do echo "$p" >> todo; done
  while read -r p rest <&3; do
    case "$p" in
      "") ;;
      "~"*) p="${p#?}"; on "$p" && appops set "$p" RUN_ANY_IN_BACKGROUND ignore </dev/null && note "quiet $p" && echo "  quiet $p" ;;
      *) off "$p" ;;
    esac
  done 3< todo
  set_to global wifi_scan_always_enabled 0
  sleep 5
  echo "Turned off $n." ;;

home)
  pm path $ME >/dev/null </dev/null || { echo "The home screen isn't installed."; exit 1; }
  # Weather for where you are, Continue Watching, Now Playing, recent apps.
  pm grant $ME android.permission.ACCESS_FINE_LOCATION </dev/null
  pm grant $ME android.permission.READ_TV_LISTINGS </dev/null 2>/dev/null
  cmd notification allow_listener $ME/$ME.NowPlaying </dev/null
  appops set $ME GET_USAGE_STATS allow </dev/null
  # Power off, and typing from a computer. Added to any accessibility services already on.
  was="$(settings get secure enabled_accessibility_services)"
  case "$was" in
    *"$ME/$ME.Power"*) ;;
    null|"") settings put secure enabled_accessibility_services $ME/$ME.Power ;;
    *) settings put secure enabled_accessibility_services "$was:$ME/$ME.Power" ;;
  esac
  set_to secure accessibility_enabled 1
  set_to secure screensaver_components $ME/$ME.Saver
  cmd package compile -m speed -f $ME >/dev/null </dev/null

  # The old home screen only goes once this one is known to stay open.
  cmd package set-home-activity --user 0 $ME/.MainActivity >/dev/null 2>&1 </dev/null
  am start -W -a android.intent.action.MAIN -c android.intent.category.HOME -n $ME/.MainActivity >/dev/null </dev/null
  sleep 4
  pidof $ME >/dev/null || { echo "It didn't stay open, so the old home screen was left on."; exit 1; }

  # Google's setup app takes over the Home button once Google's home screen is off, so it goes too. But
  # if it's the one that joined the Wi-Fi, Android would forget the network along with it.
  if on com.google.android.tungsten.setupwraith && dumpsys wifi </dev/null | grep -q 'cname=com.google.android.tungsten.setupwraith'; then
    echo "One thing is left for you. This TV's Wi-Fi was joined during its first setup, and would be forgotten now."
    echo "In Settings > Network & Internet, forget your Wi-Fi and join it again. Then run this again."
    echo "Until then Google's home screen stays."
    exit 1
  fi
  off com.google.android.apps.tv.launcherx
  off com.google.android.tvlauncher
  off com.google.android.leanbacklauncher
  off com.google.android.tungsten.setupwraith
  cmd package set-home-activity --user 0 $ME/.MainActivity >/dev/null 2>&1 </dev/null
  am force-stop com.android.tv.settings </dev/null
  input keyevent KEYCODE_HOME </dev/null
  sleep 5
  echo "Done. Press Home on the remote." ;;

undo)
  [ -f $CHANGED ] || { echo "Nothing noted as changed on this TV."; exit 0; }
  while read -r how p name was <&3; do
    case "$how" in
      quiet) appops set "$p" RUN_ANY_IN_BACKGROUND default </dev/null; echo "  back  $p" ;;
      off) pm enable --user 0 "$p" >/dev/null 2>&1 </dev/null; echo "  back  $p" ;;
      set) if [ "$was" = null ]; then settings delete "$p" "$name"; else settings put "$p" "$name" "$was"; fi >/dev/null </dev/null ;;
    esac
  done 3< $CHANGED
  # What the new home screen was allowed to do.
  was="$(settings get secure enabled_accessibility_services | tr ':' '\n' | grep -vxF "$ME/$ME.Power" | tr '\n' ':')"; was="${was%:}"
  case "$was" in ""|null) settings delete secure enabled_accessibility_services >/dev/null ;; *) settings put secure enabled_accessibility_services "$was" ;; esac
  cmd notification disallow_listener $ME/$ME.NowPlaying </dev/null
  appops set $ME GET_USAGE_STATS default </dev/null 2>/dev/null
  for h in com.google.android.apps.tv.launcherx/.home.HomeActivity com.google.android.tvlauncher/.MainActivity com.google.android.leanbacklauncher/.MainActivity; do
    on "${h%%/*}" && cmd package set-home-activity --user 0 $h >/dev/null 2>&1 </dev/null && break
  done
  rm -f $CHANGED
  input keyevent KEYCODE_HOME </dev/null
  sleep 5
  echo "Everything is back. The new home screen is still installed: hold OK on it in Google's to uninstall." ;;

*) sed -n '2,5s/^# *//p' run.sh ;;
esac
