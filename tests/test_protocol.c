// Compile the firmware frame codec on the host and check it against the same
// corpus the Python reference and the Android test use.
//
// Build: cc -std=c11 -Wall -Wextra -Werror -I ../zmk/include
//        test_protocol.c ../zmk/src/protocol.c -o /tmp/test_protocol
// Run:   /tmp/test_protocol vectors.txt

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "bridge_protocol.h"

#define MAX_FRAME 300

static int hex_to_bytes(const char *hex, uint8_t *out, size_t cap) {
    size_t n = 0;
    while (hex[0] && n < cap) {
        unsigned value;
        if (sscanf(hex, "%2x", &value) != 1) {
            break;
        }
        out[n++] = (uint8_t)value;
        hex += 2;
    }
    return (int)n;
}

int main(int argc, char **argv) {
    const char *path = argc > 1 ? argv[1] : "vectors.txt";
    FILE *f = fopen(path, "r");
    if (!f) {
        fprintf(stderr, "cannot open %s\n", path);
        return 2;
    }

    char line[1024];
    int cases = 0, failures = 0;
    while (fgets(line, sizeof line, f)) {
        if (line[0] == '#' || line[0] == '\n') {
            continue;
        }
        char *bar1 = strchr(line, '|');
        if (!bar1) {
            continue;
        }
        *bar1 = 0;
        char *bar2 = strchr(bar1 + 1, '|');
        if (!bar2) {
            continue;
        }
        *bar2 = 0;
        char *text = bar2 + 1;
        text[strcspn(text, "\r\n")] = 0;

        uint8_t frame[MAX_FRAME];
        uint8_t want_ack[MAX_FRAME];
        uint8_t ack[8];
        int frame_len = hex_to_bytes(line, frame, sizeof frame);
        int want_ack_len = hex_to_bytes(bar1 + 1, want_ack, sizeof want_ack);

        cases++;
        struct bridge_stream_frame decoded = {0};
        uint8_t status = bridge_decode_stream(frame, (size_t)frame_len, &decoded);
        size_t ack_len = bridge_encode_status(frame[0], frame[1], status, ack, sizeof ack);

        int ok = (int)ack_len == want_ack_len && memcmp(ack, want_ack, ack_len) == 0;
        if (ok && status == BRIDGE_STATUS_OK) {
            size_t text_len = strlen(text);
            ok = decoded.data_len == text_len &&
                 memcmp(decoded.data, text, text_len) == 0;
        }
        if (!ok) {
            failures++;
            fprintf(stderr, "case %d FAIL: status 0x%02x, %zu data bytes\n", cases, status,
                    decoded.data_len);
        }
    }
    fclose(f);

    printf("%d/%d cases pass\n", cases - failures, cases);
    return failures ? 1 : 0;
}
