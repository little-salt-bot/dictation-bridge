#!/usr/bin/env bash
# Run every protocol test that does not need a phone or a radio.
set -euo pipefail
cd "$(dirname "$0")"

echo "== C codec (what the firmware links) =="
cc -std=c11 -Wall -Wextra -Werror -I ../zmk/include \
   test_protocol.c ../zmk/src/protocol.c -o /tmp/bridge_test_protocol
/tmp/bridge_test_protocol vectors.txt

echo "== Python reference =="
python3 test_protocol.py

echo "== ASCII table against the US layout =="
python3 test_keymap.py
