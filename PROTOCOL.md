# SecretPad Manager Protocol v2

How the Android app talks to the SecretPad over BLE. The device is a
peripheral that exposes TWO services simultaneously:

1. HID keyboard (standard 1812) - for the computer, ignore it here.
2. Manager service - the phone app talks to THIS one only.

## v2 model: streaming, no storage

The pad stores NOTHING. The phone streams a secret in chunks; the pad
types each chunk over HID as it arrives, then ACKs. Any length of text
works - the pad never holds more than one chunk. v1 slots, wipe, LIST,
timeout are all removed.

## Pairing

- First connection triggers LE Secure Connections pairing with MITM
  protection. Device IO capability: DisplayYesNo (numeric comparison).
  Both screens show a 6-digit code; user confirms match on both ends.
- The bond persists on both sides. Later connections encrypt silently.
- All manager characteristics require an encrypted, authenticated
  connection. Reads/writes fail otherwise. The app should request
  connection priority HIGH for snappier transfers.
- **v2.7 pairing lock:** brand-new pairings are REFUSED unless the
  pairing window is open. Closed window = the pad deletes the fresh bond
  and drops the link (an attacker pairing to reach the HID bridge gets
  nothing; already-bonded hosts re-encrypt normally and never see the
  check). Open the window by **holding BOOT for 3s** (60s window) - the
  serial log prints `PAIR WINDOW OPEN`. A fresh build also auto-opens a
  120s window on the boot that performs the one-time bond wipe (every
  flash clears all bonds, and hosts must re-pair inside it).

## Advertising policy (v2.7)

The pad advertises whenever at least one seat is FREE. Seats:
- HID seat: a computer subscribed to the keyboard input report (2A4D).
- Manager seat: a client subscribed to the manager notify char (...0003).

When BOTH seats are held the pad **stops advertising** - nothing new can
discover it - and restarts the moment either seat drops (mac sleep/resume
and phone reconnects keep working). Substitutes for the old always-on
restart loop (ServerCallbacks.onConnect/onDisconnect) and the 3s watchdog.

## Manager service

Service UUID (unchanged from v1 - existing bonds keep working):
`8f1a4c50-9ab1-4e5f-8c2d-000000000001`

Characteristics:
- Write (app -> device): `...0002` - WRITE, WRITE_ENC
- Notify (device -> app): `...0003` - NOTIFY, READ, READ_ENC

## Commands

### 0x01 PING
Request: `01`
Response: `01 00 AA` (status 0x00 + magic 0xAA)
Use as a liveness check after reconnect.

### 0x09 STREAM
Request: `09 [seq u8] [dataLen u8] [data bytes UTF-8]`
Response: `09 [seq] [status]`

- The app splits the text into chunks of at most 59 bytes. Split on
  UTF-8 character boundaries - never send a partial character.
- `seq` starts at 0 and increments per chunk (wraps at 255; a wrap is
  impossible in practice - a stream that long would take minutes).
- Send chunk 0, wait for its ACK, then send chunk 1, and so on.
  THE ACK IS THE FLOW CONTROL. Never pipeline chunks.
- The ACK fires only AFTER the pad has typed the chunk, so the next
  chunk can never interleave with the previous one.
- Status: 0x00 typed, 0x01 bad frame, 0x04 not typing (HID host gone
  or queue full). On 0x04 the app aborts the stream and reports.
- An immediate status byte (0x01/0x04) can also arrive as a write
  response before typing starts. Treat any frame `09 <seq> != 00` as
  abort for that seq.

## Removed in v2

0x02 SET_SECRET, 0x03 LIST, 0x04 TYPE, 0x05 WIPE_ALL, 0x06 WIPE_ONE,
0x07 SET_TIMEOUT, 0x08 LOCK: deleted. A write of any of these gets
`<op> FF` (unknown). The pad holds no secrets, so there is nothing to
wipe, list, or time out.

### 0x0A SHORTCUT (v2.4)

Request: `0A [n u8] [mod u8] [key u8] ...` - n pairs, each pair one report.
Response: `0A [seq u8=00] [status u8]` - fires AFTER execution, same
ACK-is-the-flow-control pattern as STREAM.

- `n <= 30`: a SHORTCUT is one write, and 2 header + 2 per pair must fit 62 bytes.
- `mod` is the HID modifier bitmask: bit0 LeftCtrl, bit1 LeftShift,
  bit2 LeftAlt, bit3 LeftGUI (Cmd/Win), bit4 RightCtrl, bit5 RightShift,
  bit6 RightAlt, bit7 RightGUI. Or them together for combos.
- `key` is the raw HID usage ID (HID Usage Tables, Keyboard page 0x07):
  0x04 = a, 0x1E = 1, 0x28 = Enter, 0x29 = Escape, 0x2A = Backspace,
  0x4F = Right, 0x50 = Left, 0x51 = Down, 0x52 = Up, 0x4C = Delete,
  0x4A = Home, 0x4B = End, 0x4D = PageUp, 0x4E = PageDown, and so on.
- A pair with key `0x00` AND mod `0x00` is a WAIT tick (~60ms) - use
  between chords of a macro (e.g. Ctrl+K, wait, Ctrl+P).
- A pair with key `0x00` but a nonzero modifier presses the modifier
  ALONE (v2.5) - a bare Win/Super or Cmd press, used by the deck's
  app/URL buttons as the OS opener.
- n <= 60 pairs. The whole shortcut is ONE frame - the pad executes all
  pairs, then ACKs. The app must not send anything else until the ACK.
- Status: 0x00 executed, 0x01 bad frame, 0x04 HID host gone / queue full.

### 0x0B SEQ (v2.6)

Request: `0B [n u8] [events...]` - n key events, cumulative hold state.
Response: `0B [00] [status]` after the WHOLE sequence (same flow control).

- Key event: `[kind u8][mod u8][usage u8][wait u8]`.
  kind `01` DOWN: report gains mod bits + usage in a key slot.
  kind `02` UP: drops exactly those mod bits and that usage.
  kind `03` TAP: DOWN, 8ms, UP.
  `wait` = extra delay before the next event, 0-255ms.
- Wait event: `[kind u8=04][msLo u8][msHi u8]`, 1-5000ms.
- State is cumulative: mods pressed in one event stay held until their
  UP. Screenshot chord = DOWN(Cmd+Ctrl+Shift mods, no usage), TAP(4),
  UP(same mods) - the 4 fires while all three mods are held.
- The frame is one write, so it must fit 62 bytes: 2 header bytes plus 4 per
  key event or 3 per WAIT. `sendSeq` refuses a sequence that overflows.
- UP for an unheld usage is a no-op.
- On send failure mid-sequence the pad clears ALL held state first, so
  the computer never inherits a stuck modifier.
- Status: 0x00 executed, 0x01 bad frame, 0x04 HID gone / send failed,
  0xFF unknown event kind.

## Typing target

Typing goes to whatever has keyboard focus on the connected computer.
The app should warn the user to click into the password field first.
## ZMK implementation notes

## Control channel

Streaming text only moves characters. These ops let the app read and drive the
firmware itself: what the keyboard is doing, which keys to press, which
Bluetooth profile to use. Same characteristic, same ACK rule - one write in
flight, the ACK is the flow control.

### 0x0C STATE

Request: `0C`
Response: `0C [layersLo] [layersHi] [transport] [battery]`

- `layers` is a 16-bit bitmask of active layers, bit 0 being layer 0.
- `transport` is ZMK's own value: 0 none, 1 USB, 2 BLE.
- `battery` is 0 to 100, or 0xFF when the build does not measure it.

### 0x0D KEY

Request: `0D [mods] [usagePage] [usage]`
Response: `0D 00 [status]`

One tap: press, ~10 ms, release. `mods` is the HID modifier mask (bit 1 left
shift, bit 3 left alt, bit 4 left GUI, bit 3... see `zmk/keys.h`). Page `07` is
the keyboard page, page `0C` the consumer page that carries media and browser
keys - codes no typed character can produce.

### 0x0B SEQ

Request: `0B [n] [events...]`
Response: `0B 00 [status]`

A cumulative sequence, so a chord lands once. Events:

- `01 [mods] [usage] [waitMs]` key down, modifiers stay held
- `02 [mods] [usage] [waitMs]` key up, releases those modifiers
- `03 [mods] [usage] [waitMs]` tap
- `04 [msLo] [msHi]` wait

The whole frame is one write, so it obeys the same 62-byte budget as a chunk.

### 0x0E BT

Request: `0E [profile]`
Response: `0E [profile] [status]`

Select a Bluetooth profile - the `BT_SEL` behaviour as an op. Profile 0 to 4.

This firmware side is a ZMK module (`zmk/`), not the ESP32 pad. Two things
differ from the original, both because ZMK owns the BLE stack:

- **Chunk size is 59.** ZMK's default ATT MTU is 65, and one ATT write carries
  MTU-3 = 62 bytes INCLUDING the 3-byte frame header, so 59 is the most data a
  write can hold. Chunks of 62 built a 65-byte frame, the stack split it, and
  the firmware answered status 01 - short dictations typed and long ones did
  not. At 59 no MTU override is needed and the shield config stays at ZMK's
  defaults.
- **Pairing is simpler and weaker.** ZMK refuses pairing once five profiles are
  taken and writes a new bond into the active profile, so a bonded phone would
  occupy a keyboard pairing. Until the security decision lands, the manager
  characteristics use plain write permission and the phone connects unbonded.
  Do not put this in front of an untrusted 2.4 GHz crowd yet.
