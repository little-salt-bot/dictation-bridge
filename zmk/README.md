# ZMK side of the bridge

An out-of-tree ZMK module plus a shield. Nothing here patches ZMK.

```
zmk/
  zephyr/module.yml            module manifest (also exposes boards/)
  CMakeLists.txt               builds src/protocol.c into the image
  Kconfig                      BRIDGE_TAP_MS, BRIDGE_GAP_MS
  include/bridge_protocol.h    frame layout, statuses, chunk cap
  src/protocol.c               decode/encode, no Zephyr dependency
  boards/shields/ble_bridge/   overlay, keymap, config for nice!nano
```

`src/protocol.c` is deliberately Zephyr-free so `tests/test_protocol.c`
compiles it on a host and checks it against the same corpus the Android app
uses.

Build:

```
west build -p -b nice_nano//zmk -d build/bridge \
  -- -DSHIELD=ble_bridge -DZMK_EXTRA_MODULES=<repo>/zmk
```

Not yet written: the GATT service that calls `bridge_decode_stream()` and the
typing pump that raises `zmk_keycode_state_changed` per character.
