#!/usr/bin/env python3
"""install.sh for an iPhone: debloats a TV and gives it the new home screen, over Wi-Fi. Python and nothing else.

    python3 phone.py <tv ip>             debloat and install
    python3 phone.py <tv ip> debloat     only the debloat
    python3 phone.py <tv ip> home        only the home screen
    python3 phone.py <tv ip> undo        put everything back

Works in a-Shell mini, for TVs that listen on port 5555: those with a Network debugging switch, or with USB
debugging that also covers the network. The pairing code of newer ones needs real adb; see the README.
"""
import base64, hashlib, io, os, random, re, socket, struct, sys, tarfile, urllib.request

REPO = "T3M1N4L/glass-tv"
HERE = os.path.dirname(os.path.abspath(__file__))
DIR = "/data/local/tmp/glass-tv"


# ---------------------------------------------------------------- the key the TV remembers this phone by

def prime(bits):
    while True:
        n = random.SystemRandom().getrandbits(bits) | 3 << bits - 2 | 1
        if n % 65537 != 1 and all(n % p for p in (3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37)) and all(rabin(n) for _ in range(24)):
            return n


def rabin(n):
    d, s = n - 1, 0
    while d % 2 == 0:
        d, s = d // 2, s + 1
    x = pow(random.SystemRandom().randrange(2, n - 1), d, n)
    if x in (1, n - 1):
        return True
    for _ in range(s - 1):
        x = x * x % n
        if x == n - 1:
            return True
    return False


def key(path):
    if os.path.exists(path):
        n, d = (int(v, 16) for v in open(path).read().split())
        return n, d
    print("Making a key for this phone...")
    p, q = prime(1024), prime(1024)
    n, d = p * q, pow(65537, -1, (p - 1) * (q - 1))
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT, 0o600), "w") as f:
        f.write(f"{n:x} {d:x}")
    return n, d


def sign(n, d, token):
    """PKCS#1 v1.5. The TV's 20 random bytes stand where a SHA-1 hash would."""
    m = bytes.fromhex("3021300906052b0e03021a05000414") + token
    return pow(int.from_bytes(b"\0\1" + b"\xff" * (253 - len(m)) + b"\0" + m, "big"), d, n).to_bytes(256, "big")


def public(n):
    """Android's own layout for a public key."""
    raw = struct.pack("<II", 64, -pow(n, -1, 1 << 32) % (1 << 32)) + n.to_bytes(256, "little") \
        + pow(2, 4096, n).to_bytes(256, "little") + struct.pack("<I", 65537)
    return base64.b64encode(raw) + b" glass-tv@phone\0"


# ---------------------------------------------------------------- just enough of adb

class TV:
    def __init__(self, ip, n, d):
        self.s, self.ids = socket.create_connection((ip, 5555), 10), 0
        self.s.settimeout(90)   # time to find the remote and choose Allow
        self.put(b"CNXN", 0x01000000, 1 << 18, b"host::\0")
        signed = False
        while True:
            c, arg, size, data = self.get()
            if c == b"CNXN":
                self.max = min(size, 1 << 18)
                self.s.settimeout(600)
                return
            if c == b"STLS":
                sys.exit("This TV wants a pairing code, which needs real adb. See \"From an iPhone\" in the README.")
            if c == b"AUTH" and arg == 1:
                if signed:
                    print("Look at the TV and choose Allow.")
                    self.put(b"AUTH", 3, 0, public(n))
                else:
                    self.put(b"AUTH", 2, 0, sign(n, d, data))
                signed = True

    def put(self, c, a, b, data=b""):
        v = struct.unpack("<I", c)[0]
        self.s.sendall(struct.pack("<6I", v, a, b, len(data), sum(data) & 0xffffffff, v ^ 0xffffffff) + data)

    def read(self, n):
        out = bytearray()
        while len(out) < n:
            got = self.s.recv(min(n - len(out), 65536))
            if not got:
                sys.exit("The TV hung up.")
            out += got
        return bytes(out)

    def get(self):
        c, a, b, n, _, _ = struct.unpack("<6I", self.read(24))
        return struct.pack("<I", c), a, b, self.read(n)

    def run(self, service, send=b"", show=False):
        """Opens a service, sends it bytes, and returns what it says until it closes."""
        self.ids += 1
        me, it, out, sent, total = self.ids, None, b"", 0, len(send)
        self.put(b"OPEN", me, 0, service.encode() + b"\0")
        while True:
            c, theirs, mine, data = self.get()
            if mine != me:
                continue        # the tail of an earlier one
            if c == b"CLSE":
                if it is not None:
                    self.put(b"CLSE", me, it)
                elif not out:
                    sys.exit(f"The TV refused: {service[:60]}")
                return out.decode("utf-8", "replace").replace("\r", "")
            it = theirs
            if c == b"WRTE":
                out += data
                if show:
                    print(data.decode("utf-8", "replace").replace("\r", ""), end="", flush=True)
                self.put(b"OKAY", me, it)
            elif c == b"OKAY" and sent < total:
                part = send[sent:sent + self.max]
                self.put(b"WRTE", me, it, part)
                sent += len(part)
                if total > 1 << 20:
                    print(f"\r  {sent * 100 // total}%", end="" if sent < total else "\n", flush=True)

    def sh(self, command, show=False):
        return self.run("shell:" + command, show=show)


# ---------------------------------------------------------------- the same steps as install.sh

def fetch(url):
    print("Downloading", url.rsplit("/", 1)[1] + "...")
    with urllib.request.urlopen(url, timeout=60) as r:
        return r.read()


def scripts():
    """The tv/ folder as a .tar: from beside this file, or from GitHub if it's here on its own."""
    names = ["run.sh", "lists/google.txt", "lists/tcl.txt"]
    out = io.BytesIO()
    with tarfile.open(fileobj=out, mode="w", format=tarfile.USTAR_FORMAT) as t:
        for name in names:
            path = os.path.join(HERE, "tv", name)
            data = open(path, "rb").read() if os.path.exists(path) else fetch(f"https://raw.githubusercontent.com/{REPO}/main/tv/{name}")
            i = tarfile.TarInfo(name)
            i.size, i.mode = len(data), 0o644
            t.addfile(i, io.BytesIO(data))
    return out.getvalue()


def main():
    if len(sys.argv) not in (2, 3) or not re.fullmatch(r"[\w.-]+", sys.argv[1]) or sys.argv[2:] not in ([], ["debloat"], ["home"], ["undo"]):
        sys.exit(__doc__)
    what = (sys.argv[2:] or ["all"])[0]
    n, d = key(os.path.join(HERE, "phone.key"))
    try:
        tv = TV(sys.argv[1], n, d)
    except OSError as e:
        sys.exit(f"Can't reach port 5555 on {sys.argv[1]} ({e}).\nTurn on USB or Network debugging in the TV's Developer options, and allow\n"
                 "Local Network for this app in the iPhone's Settings. If that doesn't help, see the README.")
    if "tv" not in tv.sh("getprop ro.build.characteristics").strip().split(","):
        sys.exit("That's not a TV.")
    print("Connected to", tv.sh("getprop ro.product.model").strip())

    # Android's tar may not read from a pipe, so it goes to a file first.
    bundle = scripts()
    push(tv, bundle, DIR + ".tar")
    tv.sh(f"rm -rf {DIR}; mkdir -p {DIR} && cd {DIR} && tar -xf {DIR}.tar; rm -f {DIR}.tar")

    if what in ("all", "debloat"):
        also = ""
        for line in tv.sh(f"sh {DIR}/run.sh ask").splitlines():
            package, _, about = line.partition(" ")
            if input(f"Turn off {about.strip()}? [y/N] ").lower().startswith("y"):
                also += " " + package
        tv.sh(f"sh {DIR}/run.sh debloat{also}", show=True)
    if what in ("all", "home"):
        beside = os.path.join(HERE, "launcher/build/tvhome.apk")
        apk = open(beside, "rb").read() if os.path.exists(beside) else fetch(f"https://github.com/{REPO}/releases/latest/download/tvhome.apk")
        push(tv, apk, DIR + ".apk")
        said = tv.sh(f"pm install -r {DIR}.apk; rm -f {DIR}.apk")
        if "Success" not in said:
            sys.exit("Couldn't install the home screen: " + said.strip())
        tv.sh(f"sh {DIR}/run.sh home", show=True)
    if what == "undo":
        tv.sh(f"sh {DIR}/run.sh undo", show=True)


def push(tv, data, to):
    """head stops by itself once it has it all, which older TVs need to be told."""
    tv.run(f"exec:head -c {len(data)} > {to}", data)
    if hashlib.md5(data).hexdigest() not in tv.sh(f"md5sum {to}"):
        sys.exit(f"{to} arrived damaged. Try again.")


if __name__ == "__main__":
    main()
