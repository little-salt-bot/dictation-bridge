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
| GATT service + typing pump on the board | Built, **not flashed or tested on hardware** |
| Keyboard link advertises `dctkb` | Built into the same image |
| App link advertises `dctkb-app` | Built (second advertising set), not seen on a scanner yet |

The shield carries one button that types `a` over USB. That is the first thing
to flash: it proves enumeration and the HID path before any BLE code exists.

## Next up

1. Flash `dictation-bridge-m2.uf2`, scan with nRF Connect, confirm both
   `dctkb` and `dctkb-app` show up.
2. Install `dictation-bridge-m2.apk`, dictate, and check the text lands on the
   computer once.
3. Only then: shortcuts (`0x0A`) and key sequences (`0x0B`), which the app
   already builds but the firmware does not answer yet.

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

- nothing: the app chunks to 59 data bytes, so header plus data is 62 bytes,
  which is exactly one ATT write at ZMK's untouched default MTU of 65.
- `CONFIG_ZMK_USB=y` so the computer link is USB. HID goes to exactly one
  endpoint, and it is never the phone.

## Naming: two links, two names

The board carries two links and each must be unmistakable in a scan:

| Link | Advertised name | Where it is set |
| --- | --- | --- |
| Keyboard (computer) | `dctkb` | `CONFIG_ZMK_KEYBOARD_NAME` in the shield conf |
| Bridge (companion app) | `dctkb-app` | second advertising set, module-owned |

`dctkb` is done. `dctkb-app` is not, and it is not a config line: ZMK owns one
advertising set with one name.

- ZMK advertises with `BT_LE_ADV_OPT_USE_NAME`, so the name comes from the GAP
  device name (`app/src/ble.c:59`), which is `CONFIG_BT_DEVICE_NAME`, which
  defaults to `CONFIG_ZMK_KEYBOARD_NAME` (`app/Kconfig:27-28`).
- `zmk_ble_set_device_name()` (`app/src/ble.c:358`) does exist and re-advertises
  with a new name. It is global: it cannot give two names at the same time.
- Plan: the module creates its **own connectable extended advertising set**
  (`CONFIG_BT_EXT_ADV=y`, `bt_le_ext_adv_create()`) with its own adv data
  carrying `dctkb-app`. ZMK keeps its legacy set carrying `dctkb`. Zephyr allows
  one legacy instance plus extended instances on the same controller.
- The phone then connects to the `dctkb-app` set. The app filters on that name
  (`Protocol.APP_NAME`), so it can never attach to the keyboard link.

A phone connection already does **not** break keyboard advertising:
`update_advertising()` decides from the active profile only
(`app/src/ble.c:177-190`), so a stray central cannot silence the keyboard link.
The second set is for clarity, not to repair the radio path.

Open risks for that milestone, to check on hardware: connection-slot budget
(`CONFIG_BT_MAX_CONN`), the advertising flap when ZMK's `connected()` clears its
own status (`app/src/ble.c:513`), and extended advertising support on the
SoftDevice Controller build.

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
cd <west workspace>            # the directory holding zmk/, zephyr/, modules/
west build -p -b nice_nano//zmk -d build/bridge -s app \
  -- -DSHIELD=ble_bridge -DZMK_EXTRA_MODULES=<this repo>/zmk
```

`-s app` is required: the workspace root has no CMakeLists of its own. Set
`ZEPHYR_SDK_INSTALL_DIR` if the toolchain is not in the default place. Flash
`build/bridge/zephyr/zmk.uf2` by double-tapping reset on the nice!nano.

The module needs ZMK's app headers, which ZMK keeps private to its own target,
so `zmk/CMakeLists.txt` adds `$ZEPHYR_BASE/../app/include` and fails loudly if
that path is not a ZMK tree.

## What runs on the board

`zmk/src/bridge.c`:

- A manager service with a write characteristic (plain, no encryption) and a
  notify characteristic. `BT_GATT_SERVICE_DEFINE` puts it in the section ZMK's
  BLE init already walks, so no core change is needed.
- A typing thread with a depth-1 queue. The ACK is the flow control, so a
  second write during typing gets `0x04` instead of a growing queue.
- A US-layout ASCII table (0x20-0x7E plus newline, tab, backspace), checked
  against the layout by `tests/test_keymap.py`. Bytes outside it are skipped,
  not guessed.
- A second connectable advertising set carrying `dctkb-app` and the service
  UUID, restarted on every disconnect.

### Why the app name needed a Kconfig line

Zephyr ships a budget of **one** advertising set (`CONFIG_BT_EXT_ADV_MAX_ADV_SET`
and `CONFIG_BT_CTLR_ADV_SET` both default to 1). The first build advertised
`dctkb` and nothing else, because `bt_le_ext_adv_create()` had no set left to
give. Both have to be 2 for a keyboard set plus an app set:

```
CONFIG_BT_EXT_ADV=y
CONFIG_BT_CTLR_ADV_SET=2
CONFIG_BT_EXT_ADV_MAX_ADV_SET=2
CONFIG_BT_CTLR_ADV_DATA_LEN_MAX=191
```

The last one is the second trap. The controller also caps the data per set, at 31
bytes by default, and flags + name + service UUID is 32. Exceeding the cap fails
at runtime with packet-too-long, so the set exists but never advertises. The
module now has a `BUILD_ASSERT` on the length, so the next change that grows the
data fails the build instead of the radio.

### Why the set was created too early

With both caps raised, `bt_le_ext_adv_create()` still failed, with `-EAGAIN`. That
return value has one meaning in Zephyr: `BT_DEV_READY` is not set yet
(`zephyr/subsys/bluetooth/host/adv.c`). The host does not set that bit in
`bt_init()` when `CONFIG_BT_SETTINGS` is on and no identity is stored yet - it
leaves it to whoever calls `settings_load()`, which is ZMK, later. No init
priority can be ordered after that, so the set is created from a thread that
waits for `bt_is_ready()` first.

The diagnosis came from the board itself: with `CONFIG_BRIDGE_SELFTEST=y` it
types its result into the focused window over the keyboard link that already
works.
The firmware side of the link is not written yet, so today the board types
only the test key.

## Open decisions

- Security: the protocol expects a bonded, MITM-protected link. On ZMK a bonded
  central takes one of five keyboard pairing slots and marks BLE as the active
  output. Unbonded is simpler and keeps USB pinned, but leaves the service open
  to any nearby device. Decide before the GATT code lands.
- Hardware: nice!nano for bring-up, or a bare nRF52840 USB dongle for the final
  product (ZMK has no dongle board definition yet).
