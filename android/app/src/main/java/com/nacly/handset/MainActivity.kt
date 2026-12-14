package com.nacly.handset

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.nacly.handset.bridge.PadClient
import com.nacly.handset.bridge.PadState
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.firstOrNull

private const val MODEL_BASE =
    "https://github.com/little-salt-bot/dictation-handset-models/releases/download/model-v1"

private const val SAMPLE_RATE = 16_000

private val ACCENT = Color(0xFF70A0AF)
// Text that has no explicit colour inherits LocalContentColor, which defaults to
// black when nothing provides it. Everything here sits on BACKGROUND, so the
// root Surface supplies this instead.
private val TEXT_ON_DARK = Color(0xFFEAF1F5)
private val TEXT_MUTED_ON_DARK = Color(0xFFA9B4BC)
private val BACKGROUND = Color(0xFF101418)

/*
 * The dictation button carries whitish text, so its fill has to be dark enough to read
 * against it: whitish on the raw accent measures 2.5:1, which is worse than the near-black
 * it replaced. These fills keep 5:1 or better and still sit in the accent's hue family.
 */
private val TALK_FILL = Color(0xFF2F5A66)
private val TALK_FILL_RECORDING = Color(0xFFA34E36)
private val TALK_FILL_DISABLED = Color(0xFF2A3238)
private val TALK_TEXT = Color(0xFFEAF1F5)
private val TALK_TEXT_DISABLED = Color(0xFF9AA5AD)

class MainActivity : ComponentActivity() {

    private val permissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissions()
        // Test hook: `--es wav /sdcard/clip.wav` transcribes a file instead of the microphone.
        val wavPath = intent?.getStringExtra("wav")
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = ACCENT,
                    background = BACKGROUND,
                    surface = BACKGROUND,
                    onPrimary = TEXT_ON_DARK,
                    onBackground = TEXT_ON_DARK,
                    onSurface = TEXT_ON_DARK,
                    onSurfaceVariant = TEXT_MUTED_ON_DARK,
                )
            ) {
                // The Surface is the part that matters: it sets
                // LocalContentColor, so every Text without a colour argument is
                // light on this dark background instead of black on black.
                Surface(color = BACKGROUND, contentColor = TEXT_ON_DARK) {
                    HandsetScreen(wavPath)
                }
            }
        }
    }

    private fun requestPermissions() {
        val wanted = listOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        ).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())
    }
}

private enum class Stage { NeedsModel, Downloading, Loading, Ready, Error }

@Composable
private fun HandsetScreen(wavPath: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val modelDir = remember { File(context.filesDir, "models").apply { mkdirs() } }

    var stage by remember { mutableStateOf(if (modelFilesPresent(modelDir)) Stage.Loading else Stage.NeedsModel) }
    var progress by remember { mutableStateOf(0f) }
    var status by remember { mutableStateOf("") }
    var transcript by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<Transcriber.Result?>(null) }
    var recording by remember { mutableStateOf(false) }
    var padStatus by remember { mutableStateOf("") }
    var padReady by remember { mutableStateOf(false) }
    var padBusy by remember { mutableStateOf(false) }
    // Has the current transcript left the phone yet? Drives the Send button in
    // approval mode, and resets on every new transcription.
    var sent by remember { mutableStateOf(false) }
    var padInfo by remember { mutableStateOf<com.nacly.handset.bridge.PadClient.PadInfo?>(null) }
    var settings by remember { mutableStateOf(Settings.load(context)) }
    var showSettings by remember { mutableStateOf(false) }

    fun updateSettings(updated: Settings) {
        // Lenient: a rule row starts blank, and the strict pass would delete it mid-typing.
        // Settings.save() still writes the strict form, so a blank row never reaches disk.
        settings = updated.validated(allowBlankRules = true)
        Settings.save(context, settings)
    }

    val engine = remember { EngineHolder() }
    val capture = remember { AudioCapture() }
    val pad = remember { PadClient(context) }

    fun sendToPad(text: String) {
        if (text.isBlank()) return
        scope.launch {
            // Stopping the recording does not wait for the link. The pad may be
            // disconnected, still connecting, or dropped since the last send -
            // so a failed write is a reason to bring the link up and try once
            // more, not a reason to throw the transcript away. Without this the
            // text was lost whenever the connect was slower than the
            // transcription, which is exactly what 'I cannot send' looked like.
            var chunks = withContext(Dispatchers.IO) { pad.sendTypeText(text) }
            if (chunks < 0) {
                padBusy = true
                val device = withContext(Dispatchers.IO) { pickPad(pad) }
                if (device != null && withContext(Dispatchers.IO) { pad.connect(device) }) {
                    padReady = true
                    chunks = withContext(Dispatchers.IO) { pad.sendTypeText(text) }
                }
                padBusy = false
            }
            if (chunks >= 0) {
                sent = true
                padStatus = "Sent to computer (${chunks} chunk${if (chunks == 1) "" else "s"})"
            } else {
                // Leave the transcript unsent so the Send button stays visible
                // and the user can retry without dictating again.
                sent = false
                padReady = false
                padStatus = "Not sent - tap Send to computer to retry"
            }
        }
    }

    /**
     * Routes finished text wherever [Settings.sendTarget] points.
     *
     * The phone analogue of the desktop injection method: there is no cross-app
     * keystroke injection without shipping an IME, so the choices are the pad,
     * the clipboard, or the share sheet.
     */
    fun deliver(text: String) {
        val out = outgoingText(text, settings)
        if (out.isBlank()) return
        when (settings.sendTarget) {
            SEND_CLIPBOARD -> {
                val clip = context.getSystemService(ClipboardManager::class.java)
                clip?.setPrimaryClip(ClipData.newPlainText("Dictation", out))
                padStatus = "Copied to clipboard"
                sent = true
            }
            SEND_SHARE -> {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, out)
                }
                context.startActivity(Intent.createChooser(send, "Send dictation"))
                padStatus = "Share sheet opened"
                sent = true
            }
            else -> sendToPad(out)
        }
    }

    fun startListening() {
        if (recording || stage != Stage.Ready) return
        if (capture.start()) {
            recording = true
            transcript = ""
            result = null
            status = "Listening..."
        } else {
            status = "Microphone refused to start"
        }
    }

    fun stopAndTranscribe() {
        if (!recording) return
        recording = false
        status = "Transcribing..."
        val audio = capture.stop()
        if (audio.size < SAMPLE_RATE / 2) {
            status = "Too short to transcribe"
            return
        }
        scope.launch {
            val outcome = withContext(Dispatchers.Default) {
                runCatching {
                    engine.transcriber!!.transcribe(
                        audio,
                        language = settings.language,
                        mode = settings.transcriptMode,
                    )
                }
            }
            outcome.onSuccess {
                transcript = it.text
                result = it
                status = "Done"
                sent = false
                // Auto-send is the default: stop talking and the text is
                // already on the computer. With it off, the Send button
                // appears under the transcript instead.
                if (settings.autoSend) deliver(it.text)
            }.onFailure {
                status = "Transcription failed: ${it.message}"
            }
        }
    }

    fun loadEngine() {
        scope.launch {
            stage = Stage.Loading
            status = "Loading graphs..."
            val loaded = withContext(Dispatchers.IO) {
                runCatching { Transcriber.load(context, modelDir, settings.threads) }
            }
            loaded.onSuccess {
                engine.transcriber = it
                stage = Stage.Ready
                status = "Ready"
            }.onFailure {
                stage = Stage.Error
                status = "Load failed: ${it.message}"
            }
        }
    }

    // LaunchedEffect, not a bare call: the composition body runs more than once, and a bare call
    // loaded the 496 MB encoder twice (2.5 GB PSS, measured on a Pixel 6).
    LaunchedEffect(Unit) {
        if (stage == Stage.Loading && engine.transcriber == null) loadEngine()
    }

    // Test hook: transcribe the file passed with `--es wav <path>` once the engine is up.
    LaunchedEffect(stage, wavPath) {
        if (stage != Stage.Ready || wavPath == null || engine.transcriber == null) return@LaunchedEffect
        status = "Transcribing file..."
        val outcome = withContext(Dispatchers.Default) {
            runCatching {
                val samples = AudioCapture.readWav16k(File(wavPath))
                engine.transcriber!!.transcribe(
                    samples,
                    language = settings.language,
                    mode = settings.transcriptMode,
                )
            }
        }
        outcome.onSuccess {
            transcript = it.text
            result = it
            status = "Done"
            Log.i(
                "HandsetWav",
                "feMs=${it.feMs} encMs=${it.encMs} decMs=${it.decMs} steps=${it.steps} " +
                    "audioMs=${it.audioMs} rtf=${"%.3f".format(it.realtimeFactor)} text=${it.text}",
            )
            // Same delivery step the microphone path uses, so the hook proves the whole pipe.
            sent = false
            if (settings.autoSend) deliver(it.text)
        }.onFailure {
            status = "File transcribe failed: ${it.message}"
            Log.e("HandsetWav", "file transcribe failed", it)
        }
    }

    if (showSettings) {
        SettingsScreen(
            settings = settings,
            onChange = { updateSettings(it) },
            onClose = { showSettings = false },
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Dictation Handset", style = MaterialTheme.typography.headlineSmall, color = ACCENT)
            Spacer(Modifier.weight(1f))
            // Same affordance as SecretPad: one Bluetooth glyph carries the link state,
            // tap to find and connect. The old Connect pad button is gone.
            PadIcon(
                ready = padReady,
                busy = padBusy,
                onClick = {
                    scope.launch {
                        padBusy = true
                        padStatus = ""
                        val device = withContext(Dispatchers.IO) { pickPad(pad) }
                        if (device == null) {
                            padStatus = "Pad: none found - is the board powered and advertising dctkb-app?"
                            padReady = false
                        } else {
                            val ok = withContext(Dispatchers.IO) { pad.connect(device) }
                            padReady = ok
                            if (ok) {
                                // Proves the write + notify round trip before
                                // anything depends on it: a PING that comes
                                // back means the pad is listening and the ACK
                                // path works, so a later "nothing typed" is a
                                // typing problem, not a plumbing problem.
                                val pong = withContext(Dispatchers.IO) { pad.ping() }
                                android.util.Log.i("PadClient", "self test ping=$pong")
                                // Control channel: ask the firmware for its own
                                // state. This is the thing streaming could never
                                // tell us - transport, active layers, battery.
                                val info = withContext(Dispatchers.IO) { pad.readInfo() }
                                padInfo = info
                                android.util.Log.i("PadClient", "state ${info?.summary()}")
                            }
                            padStatus = if (ok) {
                                val where = device.name ?: device.address
                                padInfo?.let { "Pad: ready ($where) - ${it.summary()}" }
                                    ?: "Pad: ready ($where)"
                            } else {
                                "Pad: connect failed"
                            }
                        }
                        padBusy = false
                    }
                },
            )
            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = ACCENT)
            }
        }
        Text(status.ifEmpty { "Engine not loaded" }, style = MaterialTheme.typography.bodySmall)
        if (stage == Stage.Downloading) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())

        when (stage) {
            Stage.NeedsModel, Stage.Downloading -> {
                Text(
                    "The encoder and decoder are not on this phone yet. They are downloaded once " +
                        "and stay in app storage.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(
                    enabled = stage != Stage.Downloading,
                    onClick = {
                        stage = Stage.Downloading
                        scope.launch {
                            val ok = downloadModel(context, modelDir) { fraction ->
                                progress = fraction
                                status = "Downloading model: ${(fraction * 100).toInt()}%"
                            }
                            if (ok) loadEngine() else {
                                stage = Stage.Error
                                status = "Download failed"
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Download model") }
            }
            Stage.Error -> {
                Text(status, color = Color(0xFFE07A5F))
                OutlinedButton(onClick = { loadEngine() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Retry load")
                }
            }
            else -> Unit
        }

        DictationButton(
            mode = settings.pttMode,
            enabled = stage == Stage.Ready,
            recording = recording,
            onStart = { startListening() },
            onStop = { stopAndTranscribe() },
        )

        if (transcript.isNotEmpty()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                SelectionContainer {
                    Text(
                        transcript,
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
            // The button is the safety net: it appears when auto-send is off,
            // and also when an automatic send failed, so a transcript is never
            // stranded with no way to get it onto the computer.
            if (!sent) {
                Button(
                    onClick = { deliver(transcript) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Send to computer") }
            }
        }

        result?.let { r ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Timing", color = ACCENT, style = MaterialTheme.typography.labelLarge)
                    Mono("audio      ${r.audioMs} ms")
                    Mono("features   ${r.feMs} ms")
                    Mono("encoder    ${r.encMs} ms")
                    Mono("decoder    ${r.decMs} ms  (${r.steps} tokens)")
                    Mono("total      ${r.totalMs} ms")
                    Mono("real time  ${"%.2f".format(r.realtimeFactor)}x")
                }
            }
        }

        // Only shown when there is something to say: the icon carries the state, and a
        // permanent "not connected" line was just noise under a single-action screen.
        if (padStatus.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(padStatus, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Mono(text: String) {
    Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
}

/**
 * The dictation control.
 *
 * Hold mode starts capture on press and stops on release, which is what a
 * push-to-talk handset does: you speak while your thumb is down and the text
 * leaves the moment you let go. detectTapGestures/tryAwaitRelease is used
 * rather than a plain click so a finger sliding off the control still ends
 * the take instead of recording until the next tap.
 *
 * Tap mode exists because holding a button down is not possible for every
 * hand; it keeps the same two-button semantics one step at a time.
 */
@Composable
private fun DictationButton(
    mode: String,
    enabled: Boolean,
    recording: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val hold = mode == PTT_HOLD
    val background = when {
        !enabled -> TALK_FILL_DISABLED
        recording -> TALK_FILL_RECORDING
        else -> TALK_FILL
    }
    val label = when {
        !enabled -> "Engine not ready"
        hold && recording -> "Release to send"
        hold -> "Hold to talk"
        recording -> "Tap to send"
        else -> "Tap to talk"
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .height(110.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(background)
            .border(1.dp, if (enabled) ACCENT.copy(alpha = 0.55f) else Color.Transparent, RoundedCornerShape(28.dp))
            .then(
                when {
                    !enabled -> Modifier
                    hold -> Modifier.pointerInput(enabled) {
                        detectTapGestures(
                            onPress = {
                                onStart()
                                tryAwaitRelease()
                                onStop()
                            },
                        )
                    }
                    else -> Modifier.clickable { if (recording) onStop() else onStart() }
                }
            ),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = if (enabled) TALK_TEXT else TALK_TEXT_DISABLED,
        )
    }
}

/**
 * Pad link affordance, the same pattern SecretPad uses: one Bluetooth glyph in the title
 * row, tap to find and connect, and the glyph itself carries the state.
 *
 * Lucide's bluetooth geometry is drawn inline rather than pulled from an icon
 * dependency: it is ten lines of path, and material-icons-extended is 10 MB for it.
 * Shape changes only on a real state change (connected vs not), so a failed scan does
 * not make the icon flicker between glyphs.
 */
@Composable
private fun PadIcon(ready: Boolean, busy: Boolean, onClick: () -> Unit) {
    val tint = when {
        ready -> ACCENT
        busy -> Color(0xFFE0A65F)
        else -> Color(0xFF8FA0A8)
    }
    val label = when {
        ready -> "Pad connected. Tap to reconnect."
        busy -> "Finding pad."
        else -> "Pad not connected. Tap to connect."
    }
    IconButton(onClick = onClick) {
        Canvas(
            Modifier
                .size(24.dp)
                .semantics { contentDescription = label },
        ) {
            val s = size.minDimension / 24f
            translate((size.width - 24f * s) / 2f, (size.height - 24f * s) / 2f) {
                scale(s, Offset.Zero) { drawBluetoothGlyph(tint, ready, busy) }
            }
        }
    }
}

/** Bluetooth rune; side ticks when connected, a slash when it is not. */
private fun DrawScope.drawBluetoothGlyph(tint: Color, connected: Boolean, busy: Boolean) {
    val stroke = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val rune = Path().apply {
        moveTo(7f, 7f)
        lineTo(17f, 17f)
        lineTo(12f, 22f)
        lineTo(12f, 2f)
        lineTo(17f, 7f)
        lineTo(7f, 17f)
    }
    drawPath(rune, tint, style = stroke)
    when {
        connected -> {
            drawLine(tint, Offset(18f, 12f), Offset(21f, 12f), 2f, StrokeCap.Round)
            drawLine(tint, Offset(3f, 12f), Offset(6f, 12f), 2f, StrokeCap.Round)
        }
        busy -> Unit // plain rune: searching, not an error
        else -> drawLine(tint, Offset(2f, 2f), Offset(22f, 22f), 2f, StrokeCap.Round)
    }
}

private class EngineHolder {
    var transcriber: Transcriber? = null
}

private fun modelFilesPresent(dir: File): Boolean =
    listOf("encoder_int8.onnx", "decoder_cached_int8.onnx").all { File(dir, it).length() > 1_000_000 }

private suspend fun pickPad(pad: PadClient): BluetoothDevice? {
    val bonded = pad.bondedPads()
    if (bonded.isNotEmpty()) return bonded.first()
    // Take the FIRST hit and stop. scan() is a callbackFlow that only closes on
    // a scan failure, so collecting it drains forever and the outer timeout
    // throws away the device it already found - the app then reported "none
    // found" while logcat showed the board being seen hundreds of times.
    // firstOrNull() cancels the flow, which stops the scan via awaitClose.
    return runCatching {
        kotlinx.coroutines.withTimeoutOrNull(25_000) {
            pad.scan().firstOrNull()?.device
        }
    }.getOrNull()
}

private suspend fun downloadModel(
    context: Context,
    dir: File,
    onProgress: (Float) -> Unit,
): Boolean = withContext(Dispatchers.IO) {
    val files = listOf("encoder_int8.onnx", "decoder_cached_int8.onnx")
    var totalKnown = 0L
    for (name in files) {
        val target = File(dir, name)
        if (target.length() > 1_000_000) continue
        val connection = (URL("$MODEL_BASE/$name").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
        }
        try {
            if (connection.responseCode !in 200..299) return@withContext false
            val expected = connection.contentLengthLong
            val temp = File(dir, "$name.part")
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var written = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (expected > 0) onProgress((written.toFloat() / expected).coerceIn(0f, 1f))
                    }
                    totalKnown += written
                }
            }
            if (!temp.renameTo(target)) return@withContext false
        } finally {
            connection.disconnect()
        }
    }
    true
}
