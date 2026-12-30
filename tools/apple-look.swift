// Copies Apple's own typeface and symbols from this Mac into launcher/private, which git ignores.
//   swift tools/apple-look.swift
// Apple licenses both for use with its own products, so keep them, and any APK built with them, to
// yourself. Without launcher/private the launcher uses Inter and Framework7's icons instead.
import AppKit

let symbols = [
  "GEAR": "gearshape.fill", "WIFI": "wifi", "MOON": "moon.fill", "PICTURE": "photo.fill", "SUN": "cloud.sun.fill",
  "NEWS": "newspaper.fill", "BALL": "sportscourt.fill", "FILM": "film.fill", "CHIP": "memorychip.fill", "TIMER": "timer",
  "SEARCH": "magnifyingglass", "RECENT": "square.stack.fill", "BELL": "bell.fill", "SLEEP": "power", "HIDE": "eye.slash.fill",
  "LOCK": "lock.fill", "PEN": "pencil", "TRASH": "trash.fill", "OUTPUT": "airplay.audio", "PHONE": "appletvremote.gen4.fill",
  "INPUT": "tv.fill", "PLAY": "play.fill", "PAUSE": "pause.fill", "NEXT": "forward.fill", "PREVIOUS": "backward.fill",
  "OPEN": "play.rectangle.fill", "MOVE": "arrow.up.and.down.and.arrow.left.and.right", "INFO": "info.circle.fill",
  "CALENDAR": "calendar", "DISK": "internaldrive.fill", "ADJUST": "slider.horizontal.3", "LEFT": "arrow.left", "RIGHT": "arrow.right",
]
let root = URL(fileURLWithPath: CommandLine.arguments[0]).deletingLastPathComponent().deletingLastPathComponent()
let out = root.appendingPathComponent("launcher/private"), files = FileManager.default
for d in ["fonts", "symbols"] { try files.createDirectory(at: out.appendingPathComponent(d), withIntermediateDirectories: true) }
try Data(contentsOf: URL(fileURLWithPath: "/System/Library/Fonts/SFNS.ttf")).write(to: out.appendingPathComponent("fonts/SF.ttf"))

let side = 144.0, unit = side / 24   // the launcher lays icons out on a 24 x 24 grid
for (kind, name) in symbols.sorted(by: { $0.key < $1.key }) {
  let look = NSImage.SymbolConfiguration(pointSize: 18.5 * unit, weight: .medium)
  guard let image = NSImage(systemSymbolName: name, accessibilityDescription: nil)?.withSymbolConfiguration(look) else {
    print("no symbol called \(name); \(kind) stays as it is"); continue
  }
  let bits = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: Int(side), pixelsHigh: Int(side), bitsPerSample: 8, samplesPerPixel: 4,
                              hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0)!
  NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: bits)
  NSGraphicsContext.current!.imageInterpolation = .high
  let k = min(1, side / max(image.size.width, image.size.height)), w = image.size.width * k, h = image.size.height * k
  image.draw(in: NSRect(x: (side - w) / 2, y: (side - h) / 2, width: w, height: h))
  NSGraphicsContext.current!.flushGraphics()
  try bits.representation(using: .png, properties: [:])!.write(to: out.appendingPathComponent("symbols/\(kind).png"))
}
print("wrote \(out.path)")
