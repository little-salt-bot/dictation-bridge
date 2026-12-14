// Protocol constants + framing for SecretPad Manager GATT service.
// Mirrors firmware PROTOCOL.md v2.4 (streaming, no storage, shortcuts).

package com.nacly.handset.bridge

object Protocol {
    const val MANAGER_SERVICE = "8f1a4c50-9ab1-4e5f-8c2d-000000000001"
    const val CHAR_WRITE = "8f1a4c50-9ab1-4e5f-8c2d-000000000002"
    const val CHAR_NOTIFY = "8f1a4c50-9ab1-4e5f-8c2d-000000000003"

    const val OP_PING: Byte = 0x01
    const val OP_STREAM: Byte = 0x09
    // v3.2 key-event sequencer: cumulative hold-state key events.
    const val OP_SEQ: Byte = 0x0B

    // Control channel. These read or drive the firmware instead of streaming
    // text, so the app can ask what the keyboard is doing and press any key.
    const val OP_STATE: Byte = 0x0C
    const val OP_KEY: Byte = 0x0D
    const val OP_BT: Byte = 0x0E

    const val USAGE_PAGE_KEY = 0x07
    const val USAGE_PAGE_CONSUMER = 0x0C

    const val STATUS_OK: Byte = 0x00
    const val STATUS_BAD_LEN: Byte = 0x01
    const val STATUS_BUSY: Byte = 0x04
    const val STATUS_UNKNOWN: Byte = 0xFF.toByte()

    // Max data bytes per STREAM chunk. ZMK's default ATT MTU is 65 and one ATT
    // write carries MTU-3 = 62 bytes, so the 3-byte frame header has to fit
    // inside those 62 too: 62 - 3 = 59 data bytes. A 62-byte chunk makes a
    // 65-byte frame, the stack splits it, and the firmware answers status 01
    // (bad length) - short dictations passed and long ones failed. Do not
    // raise this without raising the firmware MTU first.
    const val CHUNK_MAX = 59


    // OP_SEQ frame: [0x0B][n][events...]; each event 4 or 5 bytes:
    //   kind 0x01 DOWN | 0x02 UP | 0x03 TAP: [kind][mod][usage][waitMs]
    //   kind 0x04 WAIT: [kind][msLo][msHi]  (uint16, 1-5000ms)
    // Absolute cap on events per OP_SEQ frame; the frame must also fit one
    // 62-byte write, which sendSeq checks with the real byte count.
    const val SEQ_MAX_EVENTS = 60
    const val SEQ_EVENT_DOWN: Byte = 0x01
    const val SEQ_EVENT_UP: Byte = 0x02
    const val SEQ_EVENT_TAP: Byte = 0x03
    const val SEQ_EVENT_WAIT: Byte = 0x04

    // Advertised names. The keyboard link uses KEYBOARD_NAME, the bridge
    // service the app talks to uses APP_NAME, so a scan can never pick the
    // wrong one.
    const val KEYBOARD_NAME = "dctkb"
    const val APP_NAME = "dctkb-app"

    // ---- HID modifier bits (report byte 0) ----
    const val MOD_LCTRL: Byte = 0x01
    const val MOD_LSHIFT: Byte = 0x02
    const val MOD_LALT: Byte = 0x04
    const val MOD_LGUI: Byte = 0x08
    const val MOD_RCTRL: Byte = 0x10
    const val MOD_RSHIFT: Byte = 0x20
    const val MOD_RALT: Byte = 0x40
    const val MOD_RGUI: Byte = 0x80.toByte()
}