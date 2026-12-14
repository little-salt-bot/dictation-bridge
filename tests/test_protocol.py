#!/usr/bin/env python3
"""Decode the shared frame corpus the way the firmware will, and check the ack.

This is the reference implementation. tests/test_protocol.c must agree with it,
and so must BridgeCodecTest.kt on the app side.
"""

import pathlib
import sys

OP_STREAM = 0x09
STATUS_OK = 0x00
STATUS_BAD_LEN = 0x01
STATUS_UNKNOWN = 0xFF
CHUNK_MAX = 240


def decode_stream(frame: bytes) -> tuple[int, bytes]:
    """Return (status, text). Mirrors bridge_decode_stream()."""
    if len(frame) < 3:
        return STATUS_BAD_LEN, b""
    if frame[0] != OP_STREAM:
        return STATUS_UNKNOWN, b""
    declared = frame[2]
    if declared > CHUNK_MAX or len(frame) != declared + 3:
        return STATUS_BAD_LEN, b""
    return STATUS_OK, frame[3:]


def encode_status(op: int, seq: int, status: int) -> bytes:
    return bytes([op, seq, status])


def load_vectors(path: pathlib.Path):
    for line in path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        frame_hex, ack_hex, text = line.split("|")
        yield bytes.fromhex(frame_hex), bytes.fromhex(ack_hex), text


def main() -> int:
    path = pathlib.Path(__file__).with_name("vectors.txt")
    failures = 0
    for i, (frame, want_ack, want_text) in enumerate(load_vectors(path), 1):
        status, data = decode_stream(frame)
        got_ack = encode_status(frame[0], frame[1], status) if len(frame) >= 2 else b""
        decoded = data.decode("utf-8", "replace")
        ok = got_ack == want_ack and decoded == want_text
        if not ok:
            failures += 1
            print(f"case {i} FAIL")
            print(f"  frame   {frame.hex()}")
            print(f"  ack     want {want_ack.hex()} got {got_ack.hex()}")
            print(f"  text    want {want_text!r} got {decoded!r}")
    total = i
    print(f"{total - failures}/{total} cases pass")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
