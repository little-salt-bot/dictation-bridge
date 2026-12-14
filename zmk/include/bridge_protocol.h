// Framing for the manager service the dictation app talks to.
//
// Mirrors PROTOCOL.md at the repo root, section 0x09 STREAM. Pure C with no
// Zephyr headers, so tests/test_protocol.c can compile it on a host.

#pragma once

#include <stddef.h>
#include <stdint.h>

#define BRIDGE_OP_PING 0x01
#define BRIDGE_OP_STREAM 0x09
// Ops on the manager write characteristic. PING and STREAM only move text; the
// rest is the control channel, so the app can ask the firmware what it is doing
// and press arbitrary keys instead of guessing at typed characters.
// [0x0B][n][events...]: cumulative key sequence. kind DOWN 0x01, UP 0x02,
// TAP 0x03 (each [kind][mods][usage][waitMs]), WAIT 0x04 ([kind][msLo][msHi]).
#define BRIDGE_OP_SEQ 0x0B
// [0x0C] -> [0x0C][layersLo][layersHi][transport][battery]
#define BRIDGE_OP_STATE 0x0C
// [0x0D][mods][usagePage][usage]: one tap. Page 0x07 keyboard, 0x0C consumer.
#define BRIDGE_OP_KEY 0x0D
// [0x0E][profile]: select a Bluetooth profile, the BT_SEL behaviour.
#define BRIDGE_OP_BT 0x0E

#define BRIDGE_STATUS_OK 0x00
#define BRIDGE_STATUS_BAD_LEN 0x01
#define BRIDGE_STATUS_BUSY 0x04
#define BRIDGE_STATUS_UNKNOWN 0xFF

// Largest payload one frame carries. ZMK keeps its default ATT MTU of 65, and
// One ATT write carries MTU-3 bytes: at ZMK's default MTU 65 that is 62 bytes,
// and the 3 byte header lives inside those 62. So the most data one write can
// carry is 59, not 62 - a 62 byte chunk makes a 65 byte frame, which the stack
// splits and the server rejects as a bad length. Keep in step with
// Protocol.CHUNK_MAX in the app.
#define BRIDGE_CHUNK_MAX 59

struct bridge_stream_frame {
    uint8_t seq;
    const uint8_t *data;
    size_t data_len;
};

// Validate one write. Returns BRIDGE_STATUS_OK and fills `out`, or a status the
// caller should send back.
uint8_t bridge_decode_stream(const uint8_t *frame, size_t len,
                             struct bridge_stream_frame *out);

// Build the three byte reply: [op][seq][status]. Returns bytes written, 0 when
// the buffer is too small.
size_t bridge_encode_status(uint8_t op, uint8_t seq, uint8_t status, uint8_t *out,
                            size_t cap);
