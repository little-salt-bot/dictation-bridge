#!/usr/bin/env python3
"""Check the firmware's ASCII table against the US keyboard layout.

The table in zmk/src/bridge.c is positional: entry 0 is space, entry 95 is
tilde. One missing row silently types the wrong character for everything after
it, so this parses the C source and compares it to the layout built from the
HID usage rules instead of trusting the eye.
"""

import pathlib
import re
import sys

SHIFT = 0x02

# HID usage ids for the US layout, from "HID Usage Tables" page 0x07.
CANONICAL = []


def add(ch: str, usage: int, shift: bool = False) -> None:
    CANONICAL.append((ch, usage, SHIFT if shift else 0))


add(" ", 0x2C)
for ch, usage in [("!", 0x1E), ('"', 0x34), ("#", 0x20), ("$", 0x21), ("%", 0x22),
                  ("&", 0x23), ("'", 0x34), ("(", 0x26), (")", 0x27), ("*", 0x25),
                  ("+", 0x2E), (",", 0x36), ("-", 0x2D), (".", 0x37), ("/", 0x38)]:
    add(ch, usage, shift=ch not in {"'", ",", "-", ".", "/"})
add("0", 0x27)
for d, usage in zip(range(1, 10), range(0x1E, 0x27)):
    add(str(d), usage)
for ch, usage, shift in [(":", 0x33, True), (";", 0x33, False), ("<", 0x36, True),
                         ("=", 0x2E, False), (">", 0x37, True), ("?", 0x38, True),
                         ("@", 0x1F, True)]:
    add(ch, usage, shift)
for i in range(26):  # A-Z
    add(chr(ord("A") + i), 0x04 + i, shift=True)
for ch, usage, shift in [("[", 0x2F, False), ("\\", 0x31, False), ("]", 0x30, False),
                         ("^", 0x23, True), ("_", 0x2D, True), ("`", 0x35, False)]:
    add(ch, usage, shift)
for i in range(26):  # a-z
    add(chr(ord("a") + i), 0x04 + i, shift=False)
for ch, usage in [("{", 0x2F), ("|", 0x31), ("}", 0x30), ("~", 0x35)]:
    add(ch, usage, shift=True)


def parse_table(path: pathlib.Path):
    text = path.read_text(encoding="utf-8")
    block = text.split("static const struct char_map ascii_map", 1)[1].split("};", 1)[0]
    rows = re.findall(r"\{\s*0x([0-9A-Fa-f]{2})\s*,\s*(0|S)\s*\}", block)
    return [(int(u, 16), SHIFT if m == "S" else 0) for u, m in rows]


def main() -> int:
    src = pathlib.Path(__file__).resolve().parents[1] / "zmk" / "src" / "bridge.c"
    got = parse_table(src)
    if len(got) != len(CANONICAL):
        print(f"FAIL: table has {len(got)} entries, expected {len(CANONICAL)}")
        return 1

    failures = 0
    for (ch, usage, mods), (got_usage, got_mods) in zip(CANONICAL, got):
        if (usage, mods) != (got_usage, got_mods):
            failures += 1
            print(f"FAIL {ch!r}: want usage 0x{usage:02x} mods 0x{mods:02x}, "
                  f"got 0x{got_usage:02x} 0x{got_mods:02x}")
    print(f"{len(CANONICAL) - failures}/{len(CANONICAL)} characters map correctly")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
