# glass-tv

Takes the ads and bloat off a Google TV or Android TV, and gives it a fast, Apple TV style home screen in liquid glass.
Nothing is uninstalled, and one command puts it all back.

<img src="docs/home.webp" alt="Home screen: a glass dock of apps over a black and silver wallpaper">

<table>
<tr>
<td width="50%"><img src="docs/lock-screen.webp" alt="Lock screen: a tall glass clock, with the song that's playing along the bottom"></td>
<td width="50%"><img src="docs/music.webp" alt="Control Center with the music player"></td>
</tr>
<tr><td align="center">Lock screen, with music playing</td><td align="center">Control Center and Now Playing</td></tr>
<tr>
<td><img src="docs/widgets.webp" alt="Widgets"></td>
<td><img src="docs/remote.webp" alt="Remote in a browser"></td>
</tr>
<tr><td align="center">Widgets</td><td align="center">Remote in a browser</td></tr>
</table>

## Install

From a Mac or Linux, on the same Wi-Fi as the TV:

```sh
git clone https://github.com/T3M1N4L/glass-tv && cd glass-tv
./install.sh
```

It says what to press on the TV, asks about the parts you might use, and does the rest.

| | |
|---|---|
| `./install.sh debloat` | Only the debloat |
| `./install.sh home` | Only the home screen |
| `./undo.sh` | Put everything back |
| `tools/remote.sh` | Control the TV from this computer |
| `extras/apple-music/install.sh` | Apple Music, with Now Playing |

## Or have an AI do it

Open Claude Code, or another coding agent, in this folder and paste:

```text
Debloat my TV and give it the home screen in this repo. Read README.md, install.sh and tv/run.sh first.

1. Help me turn on debugging on the TV and connect to it.
2. Save a list of what's installed and turned off now.
3. Look at what is really running and using memory. Compare it with tv/lists, and look up anything you
   don't know before suggesting it. Only turn things off, never uninstall. Leave Play Services, the
   Play Store, WebView, the keyboard, Bluetooth, casting and DRM alone.
4. Ask me which apps and features I use, then run install.sh.
5. Check with screenshots from the TV: Home works from inside an app, my apps open, sound and casting
   work (tools/cast-check.py). Tell me what you changed, what you measured, and how to undo it.

If my TV's make has no list in tv/lists, write one.
```

## From an iPhone

- **TV with a Network debugging switch:** in [a-Shell mini](https://apps.apple.com/app/a-shell-mini/id1543537943), with the TV's IP address:

  ```sh
  curl -LO https://raw.githubusercontent.com/T3M1N4L/glass-tv/main/phone.py
  python3 phone.py 192.168.1.20
  ```

- **TV that shows a pairing code** (most with Android 13 or newer): in [iSH](https://ish.app), run `apk add git curl android-tools`, then
  install as above. adb in iSH doesn't work for everyone.

## Make it yours

Everything is on the TV: hold OK on an app to move or hide it, press Menu for Control Center, go up from the dock for widgets.

To build it yourself, run `launcher/setup-mac.sh` once, then `launcher/build.sh` and `./install.sh home`. Your own wallpapers,
icons and app order go in `launcher/private/`, which git ignores. On a Mac, `swift tools/apple-look.swift` adds Apple's font and
symbols, as in the pictures. Apple's licence keeps those to yourself, so the download here uses Inter and Framework7 icons.
The wallpapers in the pictures are [Raycast's](https://www.raycast.com/wallpapers): `tools/raycast-wallpapers.sh` gets them.

## Good to know

- The home screen needs Android 11 or newer. Tested on a Chromecast with Google TV 4K, Android 14. The TCL list comes from tv-home. Not for Samsung, LG or Fire TV.
- After a restart, a TV with Wireless debugging needs it turned on again before these scripts can reach it.
- The browser remote is plain http on your own network. Don't type passwords into it from another device.

## Credits

Started from [tv-home](https://github.com/mihirgupta0900/tv-home). Debloat research from
[cleanyourtv](https://github.com/Gathin23/cleanyourtv) and [debloat-tv](https://github.com/rcland12/debloat-tv). Apple Music from
[apple-music-android-tv](https://github.com/megarohas/apple-music-android-tv). MIT. Not made by or connected with Apple or Google.
