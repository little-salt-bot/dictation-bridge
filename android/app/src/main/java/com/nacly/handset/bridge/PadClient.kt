// PadClient.kt - BLE GATT client for the SecretPad manager service.
//
// Wraps Android's BluetoothLeScanner + BluetoothGatt with a coroutine
// flow. Connect sequence matters: bond first (the manager
// characteristics are WRITE_AUTHEN/WRITE_ENC, so the CCCD write and
// every command need encryption), then MTU, then discovery, then
// subscribe. Each GATT op completes before the next starts - parallel
// ops silently fail on most Android stacks. Protocol framing mirrors
// firmware PROTOCOL.md v1.

package com.nacly.handset.bridge

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.util.Log
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.resume

sealed interface PadState {
    data object Idle : PadState
    data object Scanning : PadState
    data class Connecting(val name: String) : PadState
    data object Ready : PadState
    data class Message(val text: String) : PadState
}

data class ScanHit(val device: BluetoothDevice, val rssi: Int)

private const val TAG = "PadClient"

// 8f1a4c50-9ab1-4e5f-8c2d-000000000001 as it appears in advertising data.
private val SERVICE_UUID_LE = byteArrayOf(
    0x50, 0x4C, 0x1A, 0x8F.toByte(), 0xB1.toByte(), 0x9A.toByte(), 0x5F, 0x4E,
    0x2D, 0x8C.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x01
)

private fun ByteArray.containsSubsequence(needle: ByteArray): Boolean {
    if (needle.isEmpty() || needle.size > size) return false
    outer@ for (i in 0..(size - needle.size)) {
        for (j in needle.indices) {
            if (this[i + j] != needle[j]) continue@outer
        }
        return true
    }
    return false
}

@SuppressLint("MissingPermission")
class PadClient(private val ctx: Context) {

    private val bt = ctx.getSystemService(BluetoothManager::class.java)
    private val adapter = bt?.adapter

    private var gatt: BluetoothGatt? = null
    private var writeCh: BluetoothGattCharacteristic? = null
    private var notifyCh: BluetoothGattCharacteristic? = null

    private val _state = MutableStateFlow<PadState>(PadState.Idle)
    val state: StateFlow<PadState> = _state.asStateFlow()

    private val pending = MutableStateFlow<ByteArray?>(null)

    // ---- Scanning ----

    @SuppressLint("MissingPermission")
    fun scan(): Flow<ScanHit> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            close()
            return@callbackFlow
        }
        // No hardware scan filter on purpose. The app link is an extended
        // advertisement, and a ScanFilter.setDeviceName filter matches nothing
        // here - the scan runs and every result is dropped. Filter in code on
        // the advertised name or the service UUID instead.
        // Plain settings on purpose: this is what the system scanner uses, and
        // the system scanner is the one that reliably sees the extended
        // advertisement. setLegacy(false) is not a magic switch.
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        Log.i(TAG, "scan start mode=${settings.scanMode} legacy=${settings.legacy}")
        val service = ParcelUuid(UUID.fromString(Protocol.MANAGER_SERVICE))
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord
                val name = record?.deviceName ?: result.device.name
                // The advertised bytes are the only reliable view of an
                // extended advertisement: some stacks leave deviceName and
                // serviceUuids empty for it even though the AD structures are
                // right there.
                val raw = record?.bytes
                val isBridge = name?.contains(Protocol.APP_NAME, ignoreCase = true) == true ||
                    record?.serviceUuids?.contains(service) == true ||
                    (raw != null && raw.containsSubsequence(SERVICE_UUID_LE))
                if (isBridge) {
                    Log.i(TAG, "bridge seen ${result.device.address} name=$name")
                    trySend(ScanHit(result.device, result.rssi))
                } else {
                    Log.d(
                        TAG,
                        "skip ${result.device.address} name=$name " +
                            "bytes=${raw?.take(40)?.joinToString("") { "%02x".format(it) }}"
                    )
                }
            }

            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "scan failed $errorCode")
                close()
            }
        }
        scanner.startScan(null, settings, cb)
        awaitClose { scanner.stopScan(cb) }
    }

    // Bonded devices matching the pad's advertised name. A pad that is
    // already bonded + connected to this phone stops advertising, so a
    // scan can never see it - direct connect by MAC is the only path.
    //
    // BluetoothDevice.getName() returns null for a bond whose remote name is not
    // cached, which is the normal state after a restart. A name filter therefore
    // found nothing and every connect fell through to a 25 s scan for a board that
    // was already bonded, while dumpsys still listed the bond with the name. So the
    // candidates are all bonded devices, sorted with a name match first; connect()
    // rejects the ones without the manager service.
    @SuppressLint("MissingPermission")
    fun bondedCandidates(): List<BluetoothDevice> =
        adapter?.bondedDevices
            ?.sortedByDescending {
                it.name?.contains(Protocol.KEYBOARD_NAME, ignoreCase = true) == true ||
                    it.name?.contains(Protocol.APP_NAME, ignoreCase = true) == true
            }
            ?.toList()
            ?: emptyList()

    /**
     * Direct handle for an address we connected to before.
     *
     * `BluetoothDevice.name` is null until the remote name is cached, and the bond
     * table does not always have it after a restart. The name filter in [bondedPads]
     * then fails and the app falls back to a 25 s scan for a pad that is already
     * bonded. Remembering the address skips both.
     */
    @SuppressLint("MissingPermission")
    fun deviceFor(address: String): BluetoothDevice? = runCatching {
        adapter?.getRemoteDevice(address)
    }.getOrNull()

    // True when the BT adapter exists and is on. Checked before any scan or
    // connect: with BT off, bluetoothLeScanner is null and the scan flow
    // closes with zero emissions - first{} on it throws (crash class,
    // Pixel logcat 2026-09-28: NoSuchElementException from startScan).
    fun btReady(): Boolean = adapter?.isEnabled == true

    // ---- Connect ----
    //
    // Sequenced: CONNECT -> (bond if needed) -> MTU -> DISCOVER ->
    // SUBSCRIBE. Every step waits for its callback; a failed step
    // completes the deferred with false so the UI shows the real
    // failure instead of hanging on Connecting.

    // ---- Connect ----

    @SuppressLint("MissingPermission")
    suspend fun connect(device: BluetoothDevice, depth: Int = 0): Boolean {
        _state.value = PadState.Connecting(device.name ?: "SecretPad")
        disconnectStale()

        val connected = CompletableDeferred<Boolean>()
        val mtuDone = CompletableDeferred<Boolean>()
        val discovered = CompletableDeferred<Boolean>()
        val subscribed = CompletableDeferred<Boolean>()
        var linkUp = false

        val gattCb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(
                g: BluetoothGatt, status: Int, newState: Int
            ) {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        linkUp = true
                        // Complete the gate NOW - the link is up. Missing
                        // this made every connect wait out its full 10s
                        // timeout against an already-alive GATT link.
                        if (!connected.isCompleted) connected.complete(true)
                        // Bond first if needed: encrypted chars will not
                        // accept the CCCD write until the link is encrypted.
                        // No bonding: the bridge service is unencrypted, and a
                        // bond on this address is a keyboard pairing to ZMK,
                        // which wants a passkey and fails.
                        g.requestMtu(185)
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        linkUp = false
                        if (!connected.isCompleted) {
                            connected.complete(false)
                        } else if (gatt === g) {
                            // Post-Ready drop with nobody waiting on the
                            // connect gate. Publish the loss so the status
                            // card stops claiming "Connected" and the next
                            // resumeConnection() actually rescans (it
                            // early-returns while Ready - a stale Ready
                            // made the app lie after a background drop).
                            // Guard: disconnect()/disconnectStale() null
                            // `gatt` before the callback can fire, so a
                            // user-initiated Rescan never shows this.
                            _state.value = PadState.Message("Pad link lost")
                            g.close()
                            gatt = null
                        }
                    }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                if (!mtuDone.isCompleted) mtuDone.complete(status == 0)
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (!discovered.isCompleted) discovered.complete(status == 0)
            }

            override fun onDescriptorWrite(
                g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int
            ) {
                if (!subscribed.isCompleted) subscribed.complete(status == 0)
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                c: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                pending.value = value
            }
        }

        val g = device.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE)
        gatt = g

        // 1. GATT link
        val linkOk = withTimeoutOrNull(10_000) { connected.await() } == true
        if (!linkOk) {
            _state.value = PadState.Message("Could not connect (no response from pad)")
            g.disconnect(); g.close()
            gatt = null
            return false
        }

        // 2. No pairing step. The bridge service is unencrypted by design. A bond
        // on this address is a keyboard pairing to ZMK, which asks for a passkey
        // and fails, and it would also consume one of ZMK's keyboard profiles.

        // 3. MTU (already requested on connect; await its callback)
        val mtuOk = withTimeoutOrNull(5_000) { mtuDone.await() } == true
        if (!mtuOk) {
            // Non-fatal on devices that cap MTU; discovery still works.
        }

        // 4. Service discovery
        if (!g.discoverServices()) {
            _state.value = PadState.Message("Discovery failed to start")
            g.disconnect(); g.close()
            gatt = null
            return false
        }
        val discOk = withTimeoutOrNull(8_000) { discovered.await() } == true
        if (!discOk) {
            _state.value = PadState.Message("Service discovery timed out")
            g.disconnect(); g.close()
            gatt = null
            return false
        }

        val svc = g.getService(UUID.fromString(Protocol.MANAGER_SERVICE))
        if (svc == null) {
            g.disconnect(); g.close()
            gatt = null
            // Android's robust caching answers service discovery from a cache
            // it never filled: logcat shows 'pending service discovery, read db
            // hash first', then 'No server cache available', then an immediate
            // onSearchComplete with an empty table. The GATT link is fine and
            // the service is there - only the phone's view is empty. A second
            // connection does the real walk, so retry once instead of failing.
            if (depth == 0) {
                Log.w(TAG, "manager service missing - retrying with a fresh connection")
                delay(300)
                return connect(device, depth = 1)
            }
            _state.value = PadState.Message("Manager service missing")
            return false
        }
        writeCh = svc.getCharacteristic(UUID.fromString(Protocol.CHAR_WRITE))
        notifyCh = svc.getCharacteristic(UUID.fromString(Protocol.CHAR_NOTIFY))

        // 5. Subscribe to notify. The CCCD write on an encrypted char
        // triggers pairing if it has not happened yet; the bond wait
        // above usually got there first.
        var subOk = false
        notifyCh?.let { ch ->
            for (attempt in 1..3) {
                g.setCharacteristicNotification(ch, true)
                val cccd = ch.descriptors.firstOrNull()
                if (cccd == null) break
                // Android 13+ rejects writeDescriptor() without an
                // explicit value (compat flag 386727721). The two-arg
                // overload returns an Int error code (0 = queued), the
                // one-arg returns Boolean - normalize both to Boolean.
                val queued = if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == 0
                } else {
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    g.writeDescriptor(cccd)
                }
                if (queued && withTimeoutOrNull(5_000) { subscribed.await() } == true) {
                    subOk = true
                    break
                }
                // CCCD write can silently fail pre-bonding; one retry
                // after the bond settles usually lands.
                delay(400)
            }
        }
        if (!subOk) {
            _state.value = PadState.Message("Could not subscribe (pairing may have failed)")
            g.disconnect(); g.close()
            gatt = null
            return false
        }

        _state.value = PadState.Ready
        return true
    }


    private fun disconnectStale() {
        gatt?.disconnect()
        gatt?.close()
        gatt = null
    }

    // ---- Command send / notify receive ----

    // timeoutMs: streaming ACKs arrive AFTER the pad typed the chunk, so a
    // large chunk needs seconds, not milliseconds. Default covers PING.
    private suspend fun sendCmd(payload: ByteArray, timeoutMs: Long = 4000): ByteArray? =
        withTimeoutOrNull(timeoutMs) {
            val ch = writeCh ?: run {
                Log.w(TAG, "send: no write characteristic (link down)")
                return@withTimeoutOrNull null
            }
            pending.value = null
            ch.value = payload
            val status: Boolean? = gatt?.writeCharacteristic(ch)
            val writeOk = status == true
            if (!writeOk) {
                Log.w(TAG, "send: write rejected op=${payload[0].toInt() and 0xFF} size=${payload.size}")
                return@withTimeoutOrNull null
            }
            // No ACK inside the window means the pad never answered - link up
            // but the bridge service is not listening, or the notify
            // subscription is gone.
            val ack = pending.first { it != null }
            Log.i(
                TAG,
                "ack op=${ack!![0].toInt() and 0xFF} seq=${ack[1].toInt() and 0xFF} " +
                    "status=${ack[2].toInt() and 0xFF}"
            )
            ack
        }

    suspend fun ping(): Boolean {
        val r = sendCmd(byteArrayOf(Protocol.OP_PING)) ?: return false
        return r.size >= 3 && r[2] == 0xAA.toByte()
    }

    // Type plain text on the computer - the same chunked STREAM op the
    // vault tap uses, wrapped so deck macros can interleave text with
    // shortcuts. Returns true when every chunk ACKed.
    // Returns the number of chunks the pad typed, or -1 when a chunk failed.
    suspend fun sendTypeText(text: String): Int {
        if (text.isEmpty()) return 0
        return streamSecret(text.toCharArray()) { _, _ -> }
    }

    // ---- Control channel ----
    //
    // What the firmware is doing right now, as opposed to typing text at it.
    // transport is ZMK's enum: 0 none, 1 USB, 2 BLE. battery is 0xFF when the
    // firmware does not measure it.
    data class PadInfo(val layers: Int, val transport: Int, val battery: Int) {
        val transportName: String
            get() = when (transport) {
                1 -> "USB"
                2 -> "BLE"
                else -> "no link"
            }

        val activeLayers: List<Int>
            get() = (0..15).filter { layers and (1 shl it) != 0 }

        fun summary(): String {
            val layers = activeLayers.joinToString(",").ifEmpty { "-" }
            val batt = if (battery == 0xFF) "battery n/a" else "$battery%"
            return "$transportName, layer $layers, $batt"
        }
    }

    suspend fun readInfo(): PadInfo? {
        val r = sendCmd(byteArrayOf(Protocol.OP_STATE), timeoutMs = 3_000) ?: return null
        if (r.size < 5 || r[0] != Protocol.OP_STATE) return null
        return PadInfo(
            layers = (r[1].toInt() and 0xFF) or ((r[2].toInt() and 0xFF) shl 8),
            transport = r[3].toInt() and 0xFF,
            battery = r[4].toInt() and 0xFF,
        )
    }

    // Tap one HID key. Page 0x07 is the keyboard page, 0x0C the consumer page
    // that carries media and browser keys - codes plain typed text cannot reach.
    suspend fun sendKey(mods: Byte, usagePage: Byte, usage: Byte): Boolean {
        val payload = byteArrayOf(Protocol.OP_KEY, mods, usagePage, usage)
        val r = sendCmd(payload, timeoutMs = 5_000) ?: return false
        return r.size >= 3 && r[0] == Protocol.OP_KEY && r[2] == Protocol.STATUS_OK
    }

    // Select a Bluetooth profile, the BT_SEL behaviour as an op.
    suspend fun selectBluetoothProfile(index: Int): Boolean {
        val r = sendCmd(byteArrayOf(Protocol.OP_BT, index.toByte()), timeoutMs = 5_000) ?: return false
        return r.size >= 3 && r[1] == index.toByte() && r[2] == Protocol.STATUS_OK
    }

    // v3.2: run a cumulative key-event sequence (OP_SEQ). Mods stay held
    // across DOWNs until UP; TAP = down + 8ms + up. WAITs pace the run.
    // The pad ACKs after the whole sequence, so a screenshot-style chord
    // lands exactly once. Same flow control as sendShortcut.
    suspend fun sendSeq(events: List<KeyEvent>): Boolean {
        if (events.isEmpty() || events.size > Protocol.SEQ_MAX_EVENTS) return false
        // OP_SEQ is one write, so the whole frame must fit the same 62-byte
        // budget as a STREAM chunk: 2 header bytes plus 4 per key event or 3
        // per WAIT. Refuse oversized macros here rather than let the stack
        // reject the write.
        var bytes = 0
        for (e in events) {
            bytes += if (e.type == KeyEvent.Kind.WAIT) 3 else 4
        }
        if (bytes + 2 > Protocol.CHUNK_MAX) return false
        val payload = ByteArray(2 + bytes)
        payload[0] = Protocol.OP_SEQ
        payload[1] = events.size.toByte()
        var o = 2
        for (e in events) {
            when (e.type) {
                KeyEvent.Kind.WAIT -> {
                    payload[o++] = Protocol.SEQ_EVENT_WAIT
                    payload[o++] = (e.ms.toInt() and 0xFF).toByte()
                    payload[o++] = ((e.ms.toInt() shr 8) and 0xFF).toByte()
                }
                KeyEvent.Kind.DOWN -> {
                    payload[o++] = Protocol.SEQ_EVENT_DOWN
                    payload[o++] = e.mod.toByte()
                    payload[o++] = e.key.toByte()
                    payload[o++] = 0  // no per-event wait
                }
                KeyEvent.Kind.UP -> {
                    payload[o++] = Protocol.SEQ_EVENT_UP
                    payload[o++] = e.mod.toByte()
                    payload[o++] = e.key.toByte()
                    payload[o++] = 0
                }
                KeyEvent.Kind.TAP -> {
                    payload[o++] = Protocol.SEQ_EVENT_TAP
                    payload[o++] = e.mod.toByte()
                    payload[o++] = e.key.toByte()
                    payload[o++] = 0
                }
            }
        }
        // Typing + waits: 60 events could sum to ~30s worst case; 45s cap.
        val r = sendCmd(payload, timeoutMs = 45_000)
        return r != null && r.size >= 3 &&
            r[0] == Protocol.OP_SEQ &&
            r[1] == 0.toByte() &&
            r[2] == Protocol.STATUS_OK
    }

    // Stream one text to the pad, typing it over HID chunk by chunk.
    // Flow control per PROTOCOL.md v2: send chunk 0, wait for its ACK,
    // send chunk 1... The pad types each chunk BEFORE ACKing, so chunks
    // can never interleave. Chunk splits land on UTF-8 boundaries.
    // Returns the number of chunks typed, or -1 on failure (with reason
    // in onStatus when provided).
    suspend fun streamSecret(secret: CharArray, onProgress: (Int, Int) -> Unit = { _, _ -> }): Int {
        val bytes = secret.concatToString().toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return 0

        // Split without breaking a character. The splitter is covered by
        // BridgeCodecTest against the firmware's own test corpus.
        val chunks = BridgeCodec.chunks(secret.concatToString())
        // Local copy only - zero it as soon as the stream is done.
        val total = chunks.size
        try {
            for ((seq, chunk) in chunks.withIndex()) {
                val payload = BridgeCodec.streamFrame(seq, chunk)
                // The ACK notify fires AFTER the pad typed this chunk.
                // 62 chars x 16ms typing = ~1s; give 15s before giving up.
                val r = sendCmd(payload, timeoutMs = 15_000)
                val ok = BridgeCodec.isAckOk(r, seq)
                if (!ok) return -1
                onProgress(seq + 1, total)
            }
        } finally {
            bytes.fill(0)
            chunks.forEach { it.fill(0) }
        }
        return total
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        // Publish the loss FIRST: onConnectionStateChange's guard treats
        // any gatt but the current one as stale and skips publishing, so
        // a user-initiated disconnect (Lock app / rescan) would otherwise
        // leave the client state stuck at Ready - a zombie "connected".
        _state.value = PadState.Idle
        val g = gatt
        gatt = null
        g?.disconnect()
        g?.close()
    }
}