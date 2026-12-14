# Dictation bridge

Two halves of one link, in one repo so the wire format cannot drift:

- `android/`: the dictation app. Records, runs the speech model on the phone,
  and sends the finished text to a device over BLE.
- `zmk/`: the firmware side. A ZMK module plus a shield that turns an nRF52840
  into a USB keyboard and accepts text from the app over BLE.
- `tests/`: one corpus of frames, checked by the C codec, a Python reference,
  and a JVM test in the app.

```
Android app  --BLE: manager service-->  nRF52840 / ZMK  --USB HID-->  computer
```

The firmware stays a plain ZMK build: everything we add is a module, so
`git diff upstream/main` shows only added files.

## Status

| Part | State |
| --- | --- |
| Frame codec, firmware side (`zmk/src/protocol.c`) | Written, host-tested |
| Frame codec, app side (`BridgeCodec.kt`) | Written, JVM-tested |
| App uses the tested codec for its text stream | Done |
| Shield for nice!nano (`zmk/boards/shields/ble_bridge`) | Written, **not built or flashed yet** |
| GATT service + typing pump on the board | Not written (next step) |

The shield carries one button that types `a` over USB. That is the first thing
to flash: it proves enumeration and the HID path before any BLE code exists.

## The protocol

`PROTOCOL.md` is the contract, copied from the SecretPad firmware where this
format was first built. The app already speaks it. Section `0x09 STREAM` is the
one that matters here:

```
request   09 [seq] [len] [data]
response  09 [seq] [status]      0x00 typed, 0x01 bad frame, 0x04 busy
```

The response doubles as flow control: the board ACKs a chunk only after it has
typed it, so the app sends one chunk at a time.

Two settings in `zmk/boards/shields/ble_bridge/ble_bridge.conf` are what make
this work on ZMK's defaults:

- `CONFIG_BT_L2CAP_TX_MTU=247` (plus the ACL buffers). ZMK ships 65, which
  allows 62-byte writes and would break the app's 240-byte chunks.
- `CONFIG_ZMK_USB=y` so the computer link is USB. HID goes to exactly one
  endpoint, and it is never the phone.

## Tests

```
cd tests && ./run.sh
```

Runs the C codec (the code the firmware links) and the Python reference over
`tests/vectors.txt`. The Android test reads the same file:

```
cd android && ./gradlew :app:testDebugUnitTest
```

Gradle needs JDK 17 or newer, and this box's default is 25, which Gradle 8
rejects. Set `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` locally; on CI the
runner's JDK is already correct, so no host path is stored in the repo.

## Build the firmware

ZMK is the framework; this repo is a module and a shield on top of it.

```
west build -p -b nice_nano//zmk -d build/bridge \
  -- -DSHIELD=ble_bridge -DZMK_EXTRA_MODULES=<this repo>/zmk
```

Flash `build/bridge/zephyr/zmk.uf2` by double-tapping reset on the nice!nano.
The firmware side of the link is not written yet, so today the board types
only the test key.

## Open decisions

- Security: the protocol expects a bonded, MITM-protected link. On ZMK a bonded
  central takes one of five keyboard pairing slots and marks BLE as the active
  output. Unbonded is simpler and keeps USB pinned, but leaves the service open
  to any nearby device. Decide before the GATT code lands.
- Hardware: nice!nano for bring-up, or a bare nRF52840 USB dongle for the final
  product (ZMK has no dongle board definition yet).
