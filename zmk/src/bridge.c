// The bridge link: a manager GATT service the app writes text to, an
// advertising name of its own so a scan can tell the two links apart, and a
// typing pump that raises ZMK keycode events.
//
// Nothing here patches ZMK. The service lands in the linker section ZMK's BLE
// init already walks (same mechanism as ZMK Studio), the text is typed through
// the documented event API, and the second advertising set is a Zephyr feature.

#include <zephyr/bluetooth/bluetooth.h>
#include <zephyr/bluetooth/conn.h>
#include <zephyr/bluetooth/gatt.h>
#include <zephyr/drivers/hwinfo.h>
#include <zephyr/kernel.h>
#include <zephyr/logging/log.h>

#include <zmk/battery.h>
#include <zmk/ble.h>
#include <zmk/endpoints.h>
#include <zmk/event_manager.h>
#include <zmk/events/keycode_state_changed.h>
#include <zmk/keymap.h>
#include <zmk/keys.h>
#include <zmk/usb.h>

#include <string.h>

#include "bridge_protocol.h"

LOG_MODULE_REGISTER(bridge, CONFIG_ZMK_LOG_LEVEL);

// Advertised name for the app link. The keyboard link keeps CONFIG_ZMK_KEYBOARD_NAME.
#define BRIDGE_ADV_NAME "dctkb-app"

// ---- GATT ids -------------------------------------------------------------
// 8f1a4c50-9ab1-4e5f-8c2d-0000000000{01,02,03}

// The last field is written as a 64-bit constant so the byte-order macro does
// not shift an int wider than its type.
#define BRIDGE_UUID_SERVICE                                                                       \
    BT_UUID_128_ENCODE(0x8f1a4c50, 0x9ab1, 0x4e5f, 0x8c2d, (uint64_t)0x000000000001)
#define BRIDGE_UUID_WRITE                                                                         \
    BT_UUID_128_ENCODE(0x8f1a4c50, 0x9ab1, 0x4e5f, 0x8c2d, (uint64_t)0x000000000002)
#define BRIDGE_UUID_NOTIFY                                                                        \
    BT_UUID_128_ENCODE(0x8f1a4c50, 0x9ab1, 0x4e5f, 0x8c2d, (uint64_t)0x000000000003)

static const struct bt_uuid_128 bridge_notify_uuid = BT_UUID_INIT_128(BRIDGE_UUID_NOTIFY);

// ---- One queued chunk -----------------------------------------------------

// One queued unit of work: either a chunk of text to type, a key sequence, or a
// single key tap. The queue depth stays 1 - the ACK is the flow control either
// way - so one struct covers all three.
struct bridge_job {
    struct bt_conn *conn;
    uint8_t op;
    uint8_t seq;
    uint8_t len;
    uint8_t data[BRIDGE_CHUNK_MAX + 8];
};

// Depth 1 on purpose: the ACK is the flow control, so a second write while one
// chunk is being typed is a client bug and gets BUSY rather than a silent queue.
K_MSGQ_DEFINE(bridge_queue, sizeof(struct bridge_job), 1, 4);

static bool notify_enabled;

// ---- Typing ---------------------------------------------------------------
//
// One character per press/release pair. ZMK clears all implicit modifiers on
// any release (app/src/hid_listener.c:86), so a held shift would not survive a
// chunk. Implicit mods ride on the press: encoded = mods<<24 | page<<16 | usage.

struct char_map {
    uint8_t usage;
    uint8_t mods;
};

// US layout, ASCII 0x20..0x7E. Bit 1 is left shift.
#define S 0x02

static const struct char_map ascii_map[0x7F - 0x20] = {
    /* 0x20 */ {0x2C, 0},     {0x1E, S},   {0x34, S},   {0x20, S},   {0x21, S},
    /* 0x25 */ {0x22, S},     {0x23, S},   {0x34, 0},   {0x26, S},   {0x27, S},
    /* 0x2A */ {0x25, S},     {0x2E, S},   {0x36, 0},   {0x2D, 0},   {0x37, 0},
    /* 0x2F */ {0x38, 0},     {0x27, 0},   {0x1E, 0},   {0x1F, 0},   {0x20, 0},
    /* 0x34 */ {0x21, 0},     {0x22, 0},   {0x23, 0},   {0x24, 0},   {0x25, 0},
    /* 0x39 */ {0x26, 0},     {0x33, S},   {0x33, 0},   {0x36, S},   {0x2E, 0},
    /* 0x3E */ {0x37, S},     {0x38, S},   {0x1F, S},   {0x04, S},   {0x05, S},
    /* 0x43 */ {0x06, S},     {0x07, S},   {0x08, S},   {0x09, S},   {0x0A, S},
    /* 0x48 */ {0x0B, S},     {0x0C, S},   {0x0D, S},   {0x0E, S},   {0x0F, S},
    /* 0x4D */ {0x10, S},     {0x11, S},   {0x12, S},   {0x13, S},   {0x14, S},
    /* 0x52 */ {0x15, S},     {0x16, S},   {0x17, S},   {0x18, S},   {0x19, S},
    /* 0x57 */ {0x1A, S},     {0x1B, S},   {0x1C, S},   {0x1D, S},   {0x2F, 0},
    /* 0x5C */ {0x31, 0},     {0x30, 0},   {0x23, S},   {0x2D, S},   {0x35, 0},
    /* 0x61 */ {0x04, 0},     {0x05, 0},   {0x06, 0},   {0x07, 0},   {0x08, 0},
    /* 0x66 */ {0x09, 0},     {0x0A, 0},   {0x0B, 0},   {0x0C, 0},   {0x0D, 0},
    /* 0x6B */ {0x0E, 0},     {0x0F, 0},   {0x10, 0},   {0x11, 0},   {0x12, 0},
    /* 0x70 */ {0x13, 0},     {0x14, 0},   {0x15, 0},   {0x16, 0},   {0x17, 0},
    /* 0x75 */ {0x18, 0},     {0x19, 0},   {0x1A, 0},   {0x1B, 0},   {0x1C, 0},
    /* 0x7A */ {0x1D, 0},     {0x2F, S},   {0x31, S},   {0x30, S},   {0x35, S},
};

// Control characters a transcript can really contain.
static bool map_control(uint8_t c, struct char_map *out) {
    switch (c) {
    case '\n':
    case '\r':
        out->usage = 0x28; // Enter
        out->mods = 0;
        return true;
    case '\t':
        out->usage = 0x2B; // Tab
        out->mods = 0;
        return true;
    case 0x08:
        out->usage = 0x2A; // Backspace
        out->mods = 0;
        return true;
    default:
        return false;
    }
}

// encoded = mods << 24 | usage page << 16 | usage, which is the shape
// raise_zmk_keycode_state_changed_from_encoded() expects.
static uint32_t encode_key(uint8_t page, uint8_t usage, uint8_t mods) {
    return ((uint32_t)mods << 24) | ((uint32_t)page << 16) | usage;
}

static int tap_encoded(uint32_t encoded) {
    int err = raise_zmk_keycode_state_changed_from_encoded(encoded, true, k_uptime_get());
    if (err < 0) {
        return err;
    }
    k_msleep(CONFIG_BRIDGE_TAP_MS);
    err = raise_zmk_keycode_state_changed_from_encoded(encoded, false, k_uptime_get());
    if (err < 0) {
        return err;
    }
    k_msleep(CONFIG_BRIDGE_GAP_MS);
    return 0;
}

static int type_char(uint8_t c) {
    struct char_map m;
    if (c < 0x20 || c > 0x7E) {
        if (!map_control(c, &m)) {
            // Not on a US layout: UTF-8 continuation bytes and other scripts.
            // Skip rather than type the wrong character.
            return 0;
        }
    } else {
        m = ascii_map[c - 0x20];
    }

    return tap_encoded(encode_key(HID_USAGE_KEY, m.usage, m.mods));
}

// ---- Control channel: key sequences ---------------------------------------
//
// The app sends what it wants pressed instead of hoping the text maps to it.
// Modifiers stay held across DOWNs and are released by their UP, so a chord
// (Ctrl+Shift+S) is one sequence and lands once.

#define SEQ_DOWN 0x01
#define SEQ_UP 0x02
#define SEQ_TAP 0x03
#define SEQ_WAIT 0x04

static int run_seq(const uint8_t *ev, uint8_t len) {
    uint8_t mods = 0;
    uint8_t i = 0;
    while (i < len) {
        uint8_t kind = ev[i];
        if (kind == SEQ_WAIT) {
            if ((uint8_t)(i + 3) > len) {
                return -EINVAL;
            }
            uint16_t ms = (uint16_t)ev[i + 1] | ((uint16_t)ev[i + 2] << 8);
            i += 3;
            k_msleep(ms);
            continue;
        }
        if (kind != SEQ_DOWN && kind != SEQ_UP && kind != SEQ_TAP) {
            return -EINVAL;
        }
        if ((uint8_t)(i + 4) > len) {
            return -EINVAL;
        }
        uint8_t event_mods = ev[i + 1];
        uint8_t usage = ev[i + 2];
        uint8_t wait_ms = ev[i + 3];
        i += 4;

        uint32_t encoded = encode_key(HID_USAGE_KEY, usage, mods | event_mods);
        if (kind == SEQ_DOWN) {
            if (raise_zmk_keycode_state_changed_from_encoded(encoded, true, k_uptime_get()) < 0) {
                return -EIO;
            }
            mods |= event_mods;
        } else if (kind == SEQ_UP) {
            uint32_t released = encode_key(HID_USAGE_KEY, usage, mods | event_mods);
            if (raise_zmk_keycode_state_changed_from_encoded(released, false, k_uptime_get()) < 0) {
                return -EIO;
            }
            mods &= ~event_mods;
        } else {
            if (tap_encoded(encoded) < 0) {
                return -EIO;
            }
        }
        if (wait_ms) {
            k_msleep(wait_ms);
        }
    }
    return 0;
}

// ---- Self test ------------------------------------------------------------
// When the app link cannot advertise there is no way to see why: the board has
// no display and the phone cannot connect to it. This build types the result
// into whatever has focus on the computer instead, over the keyboard link that
// already works.

#if IS_ENABLED(CONFIG_BRIDGE_SELFTEST)
static char selftest_msg[32];

#define SELFTEST(fmt, ...) snprintf(selftest_msg, sizeof(selftest_msg), fmt, __VA_ARGS__)

static void selftest_thread(void *a, void *b, void *c) {
    ARG_UNUSED(a);
    ARG_UNUSED(b);
    ARG_UNUSED(c);

    // The message goes out three times: the keyboard link is often still
    // reconnecting right after a reset.
    int sent = 0;
    while (sent < 3) {
        if (selftest_msg[0] != '\0' && zmk_endpoint_is_connected()) {
            LOG_INF("selftest: %s", selftest_msg);
            for (const char *p = selftest_msg; *p != '\0'; p++) {
                type_char((uint8_t)*p);
            }
            type_char('\n');
            sent++;
        }
        k_msleep(3000);
    }
    selftest_msg[0] = '\0';
}

K_THREAD_DEFINE(selftest_tid, 1024, selftest_thread, NULL, NULL, NULL, K_PRIO_PREEMPT(9), 0, 0);

#else
#define SELFTEST(...) ((void)0)
#endif

// ---- Notify ---------------------------------------------------------------

static void notify_status(struct bt_conn *conn, uint8_t op, uint8_t seq, uint8_t status) {
    if (conn == NULL) {
        return;
    }
    uint8_t frame[3];
    size_t len = bridge_encode_status(op, seq, status, frame, sizeof(frame));
    if (len == 0) {
        return;
    }
    int err = bt_gatt_notify_uuid(conn, &bridge_notify_uuid.uuid, NULL, frame, len);
    if (err) {
        LOG_DBG("notify failed (err %d)", err);
    }
}

// Queue one job. Depth 1: a second write before the ACK is a client bug and
// gets BUSY rather than a silent backlog.
static bool enqueue(struct bt_conn *conn, uint8_t op, uint8_t seq, const uint8_t *data,
                    uint8_t len) {
    struct bridge_job job = {
        .conn = bt_conn_ref(conn),
        .op = op,
        .seq = seq,
        .len = len,
    };
    memcpy(job.data, data, len);
    if (k_msgq_put(&bridge_queue, &job, K_NO_WAIT) != 0) {
        bt_conn_unref(job.conn);
        return false;
    }
    return true;
}

static uint8_t battery_level(void) {
#if IS_ENABLED(CONFIG_ZMK_BATTERY_REPORTING)
    return zmk_battery_state_of_charge();
#else
    return 0xFF; // not measured on this build
#endif
}

// ---- Typing thread --------------------------------------------------------

static void bridge_thread(void *a, void *b, void *c) {
    ARG_UNUSED(a);
    ARG_UNUSED(b);
    ARG_UNUSED(c);

    struct bridge_job job;
    while (true) {
        k_msgq_get(&bridge_queue, &job, K_FOREVER);

        uint8_t status = BRIDGE_STATUS_OK;
        switch (job.op) {
        case BRIDGE_OP_SEQ:
            status = run_seq(job.data, job.len) < 0 ? BRIDGE_STATUS_BAD_LEN : BRIDGE_STATUS_OK;
            break;
        case BRIDGE_OP_KEY:
            if (job.len < 3 ||
                tap_encoded(encode_key(job.data[1], job.data[2], job.data[0])) < 0) {
                status = BRIDGE_STATUS_BAD_LEN;
            }
            break;
        default:
            for (uint8_t i = 0; i < job.len; i++) {
                if (type_char(job.data[i]) < 0) {
                    status = BRIDGE_STATUS_BUSY;
                    break;
                }
            }
            break;
        }
        LOG_INF("op 0x%02x seq %u: %u bytes, status 0x%02x", job.op, job.seq, job.len, status);

        notify_status(job.conn, job.op, job.seq, status);
        if (job.conn != NULL) {
            bt_conn_unref(job.conn);
        }
    }
}

K_THREAD_DEFINE(bridge_tid, 2048, bridge_thread, NULL, NULL, NULL, K_PRIO_PREEMPT(8), 0, 0);

// ---- GATT -----------------------------------------------------------------

static void ccc_changed(const struct bt_gatt_attr *attr, uint16_t value) {
    ARG_UNUSED(attr);
    notify_enabled = (value == BT_GATT_CCC_NOTIFY);
    LOG_DBG("notify %s", notify_enabled ? "on" : "off");
}

static ssize_t write_characteristic(struct bt_conn *conn, const struct bt_gatt_attr *attr,
                                    const void *buf, uint16_t len, uint16_t offset, uint8_t flags) {
    ARG_UNUSED(attr);
    ARG_UNUSED(flags);

    if (offset != 0) {
        return BT_GATT_ERR(BT_ATT_ERR_INVALID_OFFSET);
    }

    const uint8_t *bytes = buf;

    // Ping answers without touching the typing queue.
    if (len >= 1 && bytes[0] == BRIDGE_OP_PING) {
        uint8_t reply[3] = {BRIDGE_OP_PING, 0x00, 0xAA};
        if (notify_enabled) {
            bt_gatt_notify_uuid(conn, &bridge_notify_uuid.uuid, NULL, reply, sizeof(reply));
        }
        return len;
    }

    // ---- Control channel ----
    //
    // These read or drive the firmware itself instead of streaming characters.

    if (len >= 1 && bytes[0] == BRIDGE_OP_STATE) {
        // layers is a bitmask of active layers, transport is ZMK's own enum
        // (0 none, 1 USB, 2 BLE), battery is 0xFF when not measured.
        zmk_keymap_layers_state_t layers = zmk_keymap_layer_state();
        struct zmk_endpoint_instance ep = zmk_endpoint_get_selected();
        uint8_t reply[5] = {
            BRIDGE_OP_STATE,
            (uint8_t)(layers & 0xFF),
            (uint8_t)((layers >> 8) & 0xFF),
            (uint8_t)ep.transport,
            battery_level(),
        };
        if (notify_enabled) {
            bt_gatt_notify_uuid(conn, &bridge_notify_uuid.uuid, NULL, reply, sizeof(reply));
        }
        return len;
    }

    if (len >= 2 && bytes[0] == BRIDGE_OP_BT) {
        // BT_SEL as an op: profile indices are 0..4, matching the behaviour.
        int err = zmk_ble_prof_select(bytes[1]);
        notify_status(conn, BRIDGE_OP_BT, bytes[1], err == 0 ? BRIDGE_STATUS_OK : BRIDGE_STATUS_UNKNOWN);
        return len;
    }

    if (len >= 4 && bytes[0] == BRIDGE_OP_KEY) {
        // [mods][usagePage][usage] - one tap of any HID key, including the
        // consumer page (media keys) that typed characters cannot reach.
        uint8_t ev[3] = {bytes[1], bytes[2], bytes[3]};
        if (!enqueue(conn, BRIDGE_OP_KEY, 0, ev, sizeof(ev))) {
            notify_status(conn, BRIDGE_OP_KEY, 0, BRIDGE_STATUS_BUSY);
        }
        return len;
    }

    if (len >= 2 && bytes[0] == BRIDGE_OP_SEQ) {
        if (len - 1 > sizeof(((struct bridge_job *)0)->data)) {
            notify_status(conn, BRIDGE_OP_SEQ, 0, BRIDGE_STATUS_BAD_LEN);
            return len;
        }
        if (!enqueue(conn, BRIDGE_OP_SEQ, 0, bytes + 1, (uint8_t)(len - 1))) {
            notify_status(conn, BRIDGE_OP_SEQ, 0, BRIDGE_STATUS_BUSY);
        }
        return len;
    }

    // ---- Text ----

    struct bridge_stream_frame frame;
    uint8_t status = bridge_decode_stream(bytes, len, &frame);
    if (status != BRIDGE_STATUS_OK) {
        notify_status(conn, len >= 1 ? bytes[0] : BRIDGE_OP_STREAM, len >= 2 ? bytes[1] : 0, status);
        return len;
    }

    // No USB gate any more: ZMK routes HID to whichever endpoint is selected,
    // so USB is not a precondition. If nothing is ready the raise fails and the
    // job reports it.

    if (!enqueue(conn, BRIDGE_OP_STREAM, frame.seq, frame.data, (uint8_t)frame.data_len)) {
        notify_status(conn, BRIDGE_OP_STREAM, frame.seq, BRIDGE_STATUS_BUSY);
    }
    return len;
}

BT_GATT_SERVICE_DEFINE(
    bridge_svc, BT_GATT_PRIMARY_SERVICE(BT_UUID_DECLARE_128(BRIDGE_UUID_SERVICE)),
    BT_GATT_CHARACTERISTIC(BT_UUID_DECLARE_128(BRIDGE_UUID_WRITE),
                           BT_GATT_CHRC_WRITE | BT_GATT_CHRC_WRITE_WITHOUT_RESP,
                           BT_GATT_PERM_WRITE, NULL, write_characteristic, NULL),
    BT_GATT_CHARACTERISTIC(BT_UUID_DECLARE_128(BRIDGE_UUID_NOTIFY),
                           BT_GATT_CHRC_NOTIFY | BT_GATT_CHRC_READ, BT_GATT_PERM_READ, NULL, NULL,
                           NULL),
    BT_GATT_CCC(ccc_changed, BT_GATT_PERM_READ | BT_GATT_PERM_WRITE));

// ---- Second advertising set ----------------------------------------------

static struct bt_le_ext_adv *bridge_adv;

// Legacy advertising data is capped at 31 bytes, so this is flags plus the name
// only (14 bytes). The service UUID lives in the GATT table, where it matters;
// the app matches on the name.
static const struct bt_data bridge_ad[] = {
    BT_DATA_BYTES(BT_DATA_FLAGS, (BT_LE_AD_GENERAL | BT_LE_AD_NO_BREDR)),
    BT_DATA(BT_DATA_NAME_COMPLETE, BRIDGE_ADV_NAME, sizeof(BRIDGE_ADV_NAME) - 1),
};

// 3 bytes of flags, 2 + name. Legacy advertising data cannot exceed 31 bytes,
// and a set that is one byte too long fails at runtime and never advertises.
#define BRIDGE_AD_LEN (3 + (2 + (sizeof(BRIDGE_ADV_NAME) - 1)))
BUILD_ASSERT(BRIDGE_AD_LEN <= 31, "app advertising data does not fit 31 bytes");

static void start_bridge_adv(void) {
    if (bridge_adv == NULL) {
        return;
    }
    int err = bt_le_ext_adv_start(bridge_adv, BT_LE_EXT_ADV_START_DEFAULT);
    if (err == -EALREADY) {
        return;
    }
    if (err) {
        LOG_ERR("app advertising failed to start (err %d)", err);
        SELFTEST("BRIDGE E%d START", err);
        return;
    }
    LOG_INF("advertising as %s", BRIDGE_ADV_NAME);
}

static void adv_connected(struct bt_le_ext_adv *adv, struct bt_le_ext_adv_connected_info *info) {
    ARG_UNUSED(adv);
    ARG_UNUSED(info);
    LOG_INF("app connected");
}

static const struct bt_le_ext_adv_cb bridge_adv_cb = {
    .connected = adv_connected,
};

// A connectable set stops once it accepts a connection, and Zephyr has no
// per-set disconnect callback, so the global one restarts it. -EALREADY covers
// the case where the set is still advertising.
static void conn_disconnected(struct bt_conn *conn, uint8_t reason) {
    ARG_UNUSED(conn);
    ARG_UNUSED(reason);
    notify_enabled = false;
    if (bridge_adv != NULL) {
        start_bridge_adv();
    }
}

BT_CONN_CB_DEFINE(bridge_conn_cb) = {
    .disconnected = conn_disconnected,
};

// Runs in its own thread, not in SYS_INIT: bt_le_ext_adv_create() returns
// -EAGAIN until the host sets BT_DEV_READY, and with CONFIG_BT_SETTINGS the
// host only finishes once ZMK loads its stored identity, which is later than
// any init priority guarantees.
static void bridge_init(void) {
    int waited = 0;
    while (!bt_is_ready()) {
        if (waited >= 30000) {
            LOG_ERR("bluetooth host never became ready");
            SELFTEST("BRIDGE NOBT %d", waited / 1000);
            return;
        }
        k_msleep(100);
        waited += 100;
    }

    // The app link gets its own Bluetooth identity, so it has its own address.
    // Two sets sharing one address is what made the phone see one name and try
    // to pair the other one as a keyboard.
    uint8_t dev_id[8] = {0};
    ssize_t id_len = hwinfo_get_device_id(dev_id, sizeof(dev_id));
    if (id_len < 6) {
        LOG_WRN("no hardware id (%d); the app address will not be unique", (int)id_len);
        memset(dev_id, 0xA7, sizeof(dev_id));
    }
    bt_addr_le_t app_addr = {.type = BT_ADDR_LE_RANDOM};
    for (int i = 0; i < 6; i++) {
        app_addr.a.val[i] = dev_id[i];
    }
    // Flip a low byte before forcing the static-random bits. The nRF public
    // address comes from the same FICR bytes, so an unflipped copy is the
    // keyboard's public address wearing a random type: Android logs
    // "Address type mismatch", keeps one record for both, and the connect
    // lands on the keyboard identity. A different value gives the app link a
    // genuinely separate device on the phone.
    app_addr.a.val[0] ^= 0xFF;
    app_addr.a.val[5] |= 0xC0; // static random address

    // The identity table survives reboots - Bluetooth stores identities in
    // settings. On every boot after the first, bt_id_create() therefore answers
    // -ENOMEM because both slots (CONFIG_BT_ID_MAX=2) are already taken, which
    // is the self-test line BRIDGE E-12 ID and leaves the board with no app
    // advertising set at all. Recover the stored identities first, reuse slot 1
    // for the app link, and only create when the table has room.
    bt_addr_le_t ids[CONFIG_BT_ID_MAX];
    size_t id_count = CONFIG_BT_ID_MAX;
    bt_id_get(ids, &id_count);
    LOG_INF("%u stored identities", (unsigned)id_count);

    int app_id;
    if (id_count > 1) {
        app_id = 1;
        if (!bt_addr_le_eq(&ids[1], &app_addr)) {
            // A previous build derived a different address for this slot.
            int err = bt_id_reset((uint8_t)app_id, &app_addr, NULL);
            if (err < 0) {
                LOG_ERR("cannot repoint the app identity (err %d)", err);
                SELFTEST("BRIDGE E%d RESET", err);
                return;
            }
        }
    } else {
        app_id = bt_id_create(&app_addr, NULL);
        if (app_id < 0) {
            LOG_ERR("cannot create the app identity (err %d)", app_id);
            SELFTEST("BRIDGE E%d ID", app_id);
            return;
        }
    }

    // Legacy connectable advertising on that identity. Extended advertising
    // was the wrong tool here: the controller accepted the set and never put it
    // on the air.
    struct bt_le_adv_param param = {
        .id = (uint8_t)app_id,
        .options = BT_LE_ADV_OPT_CONN,
        .interval_min = BT_GAP_ADV_FAST_INT_MIN_2,
        .interval_max = BT_GAP_ADV_FAST_INT_MAX_2,
    };

    int err = bt_le_ext_adv_create(&param, &bridge_adv_cb, &bridge_adv);
    if (err) {
        LOG_ERR("cannot create the app advertising set (err %d)", err);
        SELFTEST("BRIDGE E%d CREATE", err);
        return;
    }
    err = bt_le_ext_adv_set_data(bridge_adv, bridge_ad, ARRAY_SIZE(bridge_ad), NULL, 0);
    if (err) {
        LOG_ERR("cannot set app advertising data (err %d)", err);
        SELFTEST("BRIDGE E%d DATA", err);
        return;
    }
    start_bridge_adv();
}

static void bridge_init_thread(void *a, void *b, void *c) {
    ARG_UNUSED(a);
    ARG_UNUSED(b);
    ARG_UNUSED(c);
    bridge_init();
}

K_THREAD_DEFINE(bridge_init_tid, 2048, bridge_init_thread, NULL, NULL, NULL, K_PRIO_PREEMPT(7), 0,
                0);

// Keeps the app link advertising. Nothing tells us when something else turns a
// connectable set off - accepting a connection does it, and so does any stop
// request that reaches the controller - so re-arm it on a slow tick. Restarting
// an enabled set answers -EALREADY, which is the common case.
static void bridge_watchdog_thread(void *a, void *b, void *c) {
    ARG_UNUSED(a);
    ARG_UNUSED(b);
    ARG_UNUSED(c);

    bool reported = false;
    while (true) {
        if (bridge_adv != NULL) {
            int err = bt_le_ext_adv_start(bridge_adv, BT_LE_EXT_ADV_START_DEFAULT);
            if (err == 0) {
                LOG_INF("app advertising re-armed");
                if (!reported) {
                    SELFTEST("ADV %s", "REARMED");
                    reported = true;
                }
            } else if (err != -EALREADY) {
                LOG_WRN("app advertising re-arm failed (err %d)", err);
                if (!reported) {
                    SELFTEST("ADV E%d", err);
                    reported = true;
                }
            } else if (!reported) {
                SELFTEST("ADV %s", "ON");
                reported = true;
            }
        }
        k_msleep(5000);
    }
}

K_THREAD_DEFINE(bridge_watchdog_tid, 1024, bridge_watchdog_thread, NULL, NULL, NULL, K_PRIO_PREEMPT(9),
                0, 0);
