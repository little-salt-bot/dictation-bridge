#include "bridge_protocol.h"

uint8_t bridge_decode_stream(const uint8_t *frame, size_t len,
                             struct bridge_stream_frame *out) {
    if (frame == NULL || out == NULL || len < 3) {
        return BRIDGE_STATUS_BAD_LEN;
    }
    if (frame[0] != BRIDGE_OP_STREAM) {
        return BRIDGE_STATUS_UNKNOWN;
    }

    uint8_t seq = frame[1];
    size_t data_len = frame[2];

    // The declared length must match the write exactly, and must fit the cap.
    if (data_len > BRIDGE_CHUNK_MAX || len != data_len + 3) {
        return BRIDGE_STATUS_BAD_LEN;
    }

    out->seq = seq;
    out->data = &frame[3];
    out->data_len = data_len;
    return BRIDGE_STATUS_OK;
}

size_t bridge_encode_status(uint8_t op, uint8_t seq, uint8_t status, uint8_t *out,
                            size_t cap) {
    if (out == NULL || cap < 3) {
        return 0;
    }
    out[0] = op;
    out[1] = seq;
    out[2] = status;
    return 3;
}
