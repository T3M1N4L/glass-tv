#!/usr/bin/env python3
"""Can phones still cast to this TV? Asks its Cast receiver to prove itself, the way a phone does.
Usage: tools/cast-check.py <tv ip>      Exit code 0: yes, 1: no."""
import os, socket, ssl, struct, sys

NS = b"urn:x-cast:com.google.cast.tp.deviceauth"


def field(n, data):
    return bytes([n << 3 | 2]) + varint(len(data)) + data


def varint(v):
    out = b""
    while v > 127:
        out, v = out + bytes([v & 127 | 128]), v >> 7
    return out + bytes([v])


def fields(b):
    i, out = 0, {}
    def num():
        nonlocal i
        v = s = 0
        while True:
            c = b[i]; i += 1; v |= (c & 127) << s; s += 7
            if c < 128: return v
    while i < len(b):
        tag = num()
        if tag & 7 == 2:
            n = num(); out[tag >> 3] = b[i:i + n]; i += n
        else:
            out[tag >> 3] = num()
    return out


ctx = ssl.create_default_context()
ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE   # the receiver signs its own; the proof is inside
challenge = field(1, field(2, os.urandom(16)))
msg = b"\x08\x00" + field(2, b"sender-0") + field(3, b"receiver-0") + field(4, NS) + b"\x28\x01" + field(7, challenge)
try:
    with ctx.wrap_socket(socket.create_connection((sys.argv[1], 8009), 6)) as s:
        s.sendall(struct.pack(">I", len(msg)) + msg)
        f = s.makefile("rb")
        reply = fields(f.read(struct.unpack(">I", f.read(4))[0]))
except (OSError, struct.error) as e:
    sys.exit(f"The TV's Cast receiver didn't answer: {e}")
answer = fields(reply.get(7, b""))
signed = len(fields(answer[2]).get(1, b"")) if 2 in answer else 0
print("Casting works." if signed else "Casting is broken: the receiver lost its credentials.\n"
      "Bring them back with: adb shell pm enable com.google.android.tungsten.setupwraith, then restart the TV.")
sys.exit(0 if signed else 1)
