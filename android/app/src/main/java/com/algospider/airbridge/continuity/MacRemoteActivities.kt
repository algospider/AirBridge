package com.algospider.airbridge.continuity

import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaScannerConnection
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.MacPeerInfo
import com.algospider.airbridge.ui.components.GlassActionPill
import com.algospider.airbridge.ui.theme.AirGlassTokens
import com.algospider.airbridge.ui.theme.AtmosphericGlassBackdrop
import com.algospider.airbridge.ui.theme.frostedGlass
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

object MjpegStreamReader {
    private val inputExec = Executors.newSingleThreadExecutor()

    fun streamFrames(
        urlStr: String,
        token: String,
        shouldContinue: () -> Boolean,
        onFrame: (ByteArray, ImageBitmap) -> Unit,
        onError: (String) -> Unit
    ) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                setRequestProperty("X-AirBridge-Token", token)
                connectTimeout = 4000
                readTimeout = 10000
            }
            if (conn.responseCode >= 300) {
                val errBody = try {
                    conn.errorStream?.bufferedReader()?.readText().orEmpty()
                } catch (_: Throwable) {
                    ""
                }
                val parsedErr = try {
                    JSONObject(errBody).optString("error")
                } catch (_: Throwable) {
                    ""
                }
                onError(parsedErr.ifBlank { "Stream refused (HTTP ${conn.responseCode}) — check Mac permissions" })
                return
            }
            val inp = BufferedInputStream(conn.inputStream, 64 * 1024)
            while (shouldContinue()) {
                var contentLen = -1
                var sawHeaders = false
                while (shouldContinue()) {
                    val line = readHeaderLine(inp) ?: return
                    if (line.isEmpty()) {
                        if (sawHeaders) break
                        continue
                    }
                    sawHeaders = true
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLen = line.substringAfter(':').trim().toIntOrNull() ?: -1
                    }
                }
                if (contentLen <= 0 || contentLen > 12 * 1024 * 1024) continue
                val frame = ByteArray(contentLen)
                var off = 0
                while (off < contentLen && shouldContinue()) {
                    val n = inp.read(frame, off, contentLen - off)
                    if (n < 0) return
                    off += n
                }
                if (off == contentLen) {
                    val bmp = BitmapFactory.decodeByteArray(frame, 0, frame.size)
                    if (bmp != null) {
                        onFrame(frame, bmp.asImageBitmap())
                    }
                }
            }
        } catch (t: Throwable) {
            if (shouldContinue()) {
                onError(t.message ?: "Stream disconnected")
            }
        } finally {
            try {
                conn?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun readHeaderLine(inp: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(64)
        var prevCr = false
        while (true) {
            val b = inp.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("ISO-8859-1")
            if (b == '\n'.code) {
                val raw = baos.toByteArray()
                val len = if (prevCr && raw.isNotEmpty()) raw.size - 1 else raw.size
                return String(raw, 0, len, StandardCharsets.ISO_8859_1)
            }
            baos.write(b)
            prevCr = (b == '\r'.code)
        }
    }

    fun sendMacInput(peer: MacPeerInfo, token: String, payload: JSONObject, onPermError: ((String) -> Unit)? = null) {
        if (!peer.isConfigured) return
        inputExec.execute {
            try {
                val bytes = payload.toString().toByteArray(StandardCharsets.UTF_8)
                val conn = (URL("http://${peer.host}:${peer.mediaPort}/input").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("X-AirBridge-Token", token)
                    setRequestProperty("Content-Type", "application/json")
                    setFixedLengthStreamingMode(bytes.size.toLong())
                    connectTimeout = 1500
                    readTimeout = 2000
                }
                try {
                    conn.outputStream.use { it.write(bytes) }
                    if (conn.responseCode == 403) {
                        val txt = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                        if (txt.contains("accessibility")) {
                            onPermError?.invoke("Enable Accessibility for AirBridge on your Mac to control mouse & keyboard")
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (_: Throwable) {
            }
        }
    }
}

class MacRemoteDisplayActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        val peer = BridgeConfig.getMacPeer(this)
        val token = BridgeConfig.getOrCreateToken(this)
        val initialMode = intent?.getStringExtra("mode") ?: "mirror"

        setContent {
            var frameBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
            var frameW by remember { mutableStateOf(1440) }
            var frameH by remember { mutableStateOf(900) }
            var boxSize by remember { mutableStateOf(IntSize(1, 1)) }
            var streamErr by remember { mutableStateOf<String?>(null) }
            var displayMode by remember { mutableStateOf(initialMode) } // "mirror" | "extend"
            var macAudioOn by remember { mutableStateOf(false) }
            var trackpadMode by remember { mutableStateOf(false) }
            var showKeyboard by remember { mutableStateOf(false) }
            var textDraft by remember { mutableStateOf("") }
            var zoomLevel by remember { mutableFloatStateOf(1.0f) }

            DisposableEffect(peer.host, peer.mediaPort, displayMode) {
                var active = true
                frameBitmap = null
                streamErr = null
                val t = Thread({
                    MjpegStreamReader.streamFrames(
                        urlStr = "http://${peer.host}:${peer.mediaPort}/screen/stream?mode=$displayMode",
                        token = token,
                        shouldContinue = { active },
                        onFrame = { _, bmp ->
                            runOnUiThread {
                                streamErr = null
                                frameW = bmp.width
                                frameH = bmp.height
                                frameBitmap = bmp
                            }
                        },
                        onError = { msg -> runOnUiThread { streamErr = msg } }
                    )
                }, "MacScreenStream").apply { start() }
                onDispose {
                    active = false
                    t.interrupt()
                }
            }

            DisposableEffect(peer.host, peer.mediaPort, macAudioOn) {
                if (!macAudioOn) return@DisposableEffect onDispose {}
                var active = true
                val t = Thread({
                    val sr = 48000
                    val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                        .coerceAtLeast(4096)
                    val track = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(sr)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(minBuf * 2)
                        .build()
                    var conn: HttpURLConnection? = null
                    try {
                        conn = (URL("http://${peer.host}:${peer.mediaPort}/screen/audio").openConnection() as HttpURLConnection).apply {
                            setRequestProperty("X-AirBridge-Token", token)
                            connectTimeout = 4000
                            readTimeout = 10000
                        }
                        if (conn.responseCode < 300) {
                            track.play()
                            val buf = ByteArray(3840)
                            conn.inputStream.use { ins ->
                                while (active) {
                                    val n = ins.read(buf)
                                    if (n <= 0) break
                                    track.write(buf, 0, n)
                                }
                            }
                        }
                    } catch (_: Throwable) {
                    } finally {
                        try {
                            conn?.disconnect()
                            track.stop()
                            track.release()
                        } catch (_: Throwable) {
                        }
                    }
                }, "MacSysAudio").apply { start() }
                onDispose {
                    active = false
                    t.interrupt()
                }
            }

            AtmosphericGlassBackdrop {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    // Compact Top Controls Bar
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            GlassActionPill(
                                label = if (displayMode == "extend") "Extend 2nd" else "Mirror",
                                primary = displayMode == "extend",
                                icon = Icons.Rounded.DesktopWindows,
                                onClick = { displayMode = if (displayMode == "mirror") "extend" else "mirror" }
                            )
                            GlassActionPill(
                                label = if (trackpadMode) "Trackpad" else "Touch",
                                primary = false,
                                icon = if (trackpadMode) Icons.Rounded.Mouse else Icons.Rounded.TouchApp,
                                onClick = { trackpadMode = !trackpadMode }
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .frostedGlass(
                                        CircleShape,
                                        fill = if (zoomLevel > 1.05f) AirGlassTokens.Accent.copy(alpha = 0.22f) else AirGlassTokens.GlassFillSubtle,
                                        topGlowRadiusDp = 19.dp
                                    )
                                    .clickable { zoomLevel = if (zoomLevel >= 2.2f) 1.0f else zoomLevel + 0.6f },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom", tint = if (zoomLevel > 1.05f) AirGlassTokens.Accent else AirGlassTokens.TextSecondary, modifier = Modifier.size(17.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .frostedGlass(
                                        CircleShape,
                                        fill = if (macAudioOn) AirGlassTokens.Live.copy(alpha = 0.18f) else AirGlassTokens.GlassFillSubtle,
                                        topGlowRadiusDp = 19.dp
                                    )
                                    .clickable { macAudioOn = !macAudioOn },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    if (macAudioOn) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                                    contentDescription = "Mac Sound",
                                    tint = if (macAudioOn) AirGlassTokens.Live else AirGlassTokens.TextSecondary,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .frostedGlass(
                                        CircleShape,
                                        fill = if (showKeyboard) AirGlassTokens.Accent.copy(alpha = 0.22f) else AirGlassTokens.GlassFillSubtle,
                                        topGlowRadiusDp = 19.dp
                                    )
                                    .clickable { showKeyboard = !showKeyboard },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Keyboard, contentDescription = "Keyboard", tint = AirGlassTokens.Accent, modifier = Modifier.size(17.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .frostedGlass(CircleShape, fill = AirGlassTokens.DangerGlassBg, topGlowRadiusDp = 19.dp)
                                    .clickable { finish() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = AirGlassTokens.Danger, modifier = Modifier.size(17.dp))
                            }
                        }
                    }

                    // Screen Viewport
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clipToBounds()
                            .background(Color.Black)
                            .onSizeChanged { boxSize = it }
                            .pointerInput(trackpadMode, displayMode, frameW, frameH) {
                                detectTapGestures(
                                    onTap = { off ->
                                        val action = if (trackpadMode) "click_current" else "click"
                                        val (nx, ny) = ContinuityModels.mapViewPointToRemoteNormalized(
                                            off.x, off.y, boxSize.width.toFloat(), boxSize.height.toFloat(), frameW, frameH
                                        )
                                        MjpegStreamReader.sendMacInput(
                                            peer, token,
                                            JSONObject().put("action", action).put("displayMode", displayMode).put("x", nx.toDouble()).put("y", ny.toDouble())
                                        ) { err -> runOnUiThread { streamErr = err } }
                                    },
                                    onDoubleTap = { off ->
                                        val (nx, ny) = ContinuityModels.mapViewPointToRemoteNormalized(
                                            off.x, off.y, boxSize.width.toFloat(), boxSize.height.toFloat(), frameW, frameH
                                        )
                                        MjpegStreamReader.sendMacInput(
                                            peer, token,
                                            JSONObject().put("action", "double_click").put("displayMode", displayMode).put("x", nx.toDouble()).put("y", ny.toDouble())
                                        )
                                    },
                                    onLongPress = { off ->
                                        val (nx, ny) = ContinuityModels.mapViewPointToRemoteNormalized(
                                            off.x, off.y, boxSize.width.toFloat(), boxSize.height.toFloat(), frameW, frameH
                                        )
                                        MjpegStreamReader.sendMacInput(
                                            peer, token,
                                            JSONObject().put("action", "right_click").put("displayMode", displayMode).put("x", nx.toDouble()).put("y", ny.toDouble())
                                        )
                                    }
                                )
                            }
                            .pointerInput(trackpadMode, displayMode, frameW, frameH) {
                                detectDragGestures(
                                    onDragStart = { off ->
                                        if (!trackpadMode) {
                                            val (nx, ny) = ContinuityModels.mapViewPointToRemoteNormalized(
                                                off.x, off.y, boxSize.width.toFloat(), boxSize.height.toFloat(), frameW, frameH
                                            )
                                            MjpegStreamReader.sendMacInput(
                                                peer, token,
                                                JSONObject().put("action", "down").put("displayMode", displayMode).put("x", nx.toDouble()).put("y", ny.toDouble())
                                            )
                                        }
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        if (trackpadMode) {
                                            MjpegStreamReader.sendMacInput(
                                                peer, token,
                                                JSONObject().put("action", "move_rel").put("displayMode", displayMode).put("dx", dragAmount.x.toDouble()).put("dy", dragAmount.y.toDouble())
                                            )
                                        } else {
                                            val (nx, ny) = ContinuityModels.mapViewPointToRemoteNormalized(
                                                change.position.x, change.position.y, boxSize.width.toFloat(), boxSize.height.toFloat(), frameW, frameH
                                            )
                                            MjpegStreamReader.sendMacInput(
                                                peer, token,
                                                JSONObject().put("action", "drag_move").put("displayMode", displayMode).put("x", nx.toDouble()).put("y", ny.toDouble())
                                            )
                                        }
                                    },
                                    onDragEnd = {
                                        if (!trackpadMode) {
                                            MjpegStreamReader.sendMacInput(peer, token, JSONObject().put("action", "up").put("displayMode", displayMode))
                                        }
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        val bmp = frameBitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp,
                                contentDescription = "Mac Display",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer(scaleX = zoomLevel, scaleY = zoomLevel),
                                contentScale = ContentScale.Fit
                            )
                        } else {
                            Text(
                                text = streamErr ?: "Connecting to Mac ${if (displayMode == "extend") "Extended Display" else "Screen"}...",
                                color = AirGlassTokens.TextSecondary,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(24.dp)
                            )
                        }
                        if (streamErr != null && bmp != null) {
                            Text(
                                text = streamErr!!,
                                color = AirGlassTokens.Danger,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(8.dp)
                                    .background(Color(0xCC060A0F), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }

                        // Quick scroll buttons floating bottom-right for effortless scrolling
                        Column(
                            modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .frostedGlass(CircleShape, fill = Color(0x99101823), topGlowRadiusDp = 18.dp)
                                    .clickable {
                                        MjpegStreamReader.sendMacInput(peer, token, JSONObject().put("action", "scroll").put("dy", 120).put("dx", 0))
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.ArrowUpward, contentDescription = "Scroll Up", tint = AirGlassTokens.TextPrimary, modifier = Modifier.size(16.dp))
                            }
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .frostedGlass(CircleShape, fill = Color(0x99101823), topGlowRadiusDp = 18.dp)
                                    .clickable {
                                        MjpegStreamReader.sendMacInput(peer, token, JSONObject().put("action", "scroll").put("dy", -120).put("dx", 0))
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.ArrowDownward, contentDescription = "Scroll Down", tint = AirGlassTokens.TextPrimary, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    // Expandable Keyboard & Mac Shortcuts Bar
                    if (showKeyboard) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(AirGlassTokens.GlassFillElevated)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(
                                    listOf(
                                        "Esc" to "escape",
                                        "Tab" to "tab",
                                        "Spotlight" to "cmd_space",
                                        "App Switch" to "cmd_tab",
                                        "Copy" to "cmd_c",
                                        "Paste" to "cmd_v",
                                        "Backspace" to "backspace",
                                        "Enter" to "enter",
                                        "Vol-" to "remote:vol_down",
                                        "Vol+" to "remote:vol_up",
                                        "Play/Pause" to "remote:play_pause",
                                        "Lock Mac" to "remote:lock"
                                    )
                                ) { (label, cmd) ->
                                    Box(
                                        modifier = Modifier
                                            .frostedGlass(RoundedCornerShape(8.dp), fill = AirGlassTokens.GlassFillSubtle, topGlowRadiusDp = 8.dp)
                                            .clickable {
                                                if (cmd.startsWith("remote:")) {
                                                    ContinuityHub.sendMacRemoteCommand(this@MacRemoteDisplayActivity, cmd.removePrefix("remote:"))
                                                } else {
                                                    MjpegStreamReader.sendMacInput(peer, token, JSONObject().put("action", "key").put("key", cmd))
                                                }
                                            }
                                            .padding(horizontal = 9.dp, vertical = 6.dp)
                                    ) {
                                        Text(label, color = AirGlassTokens.TextPrimary, fontSize = 11.sp)
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .frostedGlass(RoundedCornerShape(10.dp), fill = Color(0x66060A0F), topGlowRadiusDp = 10.dp)
                                        .padding(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    BasicTextField(
                                        value = textDraft,
                                        onValueChange = { textDraft = it },
                                        singleLine = true,
                                        cursorBrush = SolidColor(AirGlassTokens.Accent),
                                        textStyle = TextStyle(color = AirGlassTokens.TextPrimary, fontSize = 13.sp),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                        keyboardActions = KeyboardActions(onSend = {
                                            if (textDraft.isNotEmpty()) {
                                                MjpegStreamReader.sendMacInput(peer, token, JSONObject().put("action", "text").put("text", textDraft))
                                                textDraft = ""
                                            }
                                        }),
                                        decorationBox = { inner ->
                                            if (textDraft.isEmpty()) Text("Type text to send to Mac...", color = AirGlassTokens.TextMuted, fontSize = 13.sp)
                                            inner()
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                GlassActionPill("Type", primary = true) {
                                    if (textDraft.isNotEmpty()) {
                                        MjpegStreamReader.sendMacInput(peer, token, JSONObject().put("action", "text").put("text", textDraft))
                                        textDraft = ""
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

class MacCameraActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        val peer = BridgeConfig.getMacPeer(this)
        val token = BridgeConfig.getOrCreateToken(this)

        setContent {
            var frameBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
            var lastJpeg by remember { mutableStateOf<ByteArray?>(null) }
            var errMsg by remember { mutableStateOf<String?>(null) }

            DisposableEffect(peer.host, peer.mediaPort) {
                var active = true
                val t = Thread({
                    MjpegStreamReader.streamFrames(
                        urlStr = "http://${peer.host}:${peer.mediaPort}/camera/stream",
                        token = token,
                        shouldContinue = { active },
                        onFrame = { raw, bmp ->
                            runOnUiThread {
                                errMsg = null
                                lastJpeg = raw
                                frameBitmap = bmp
                            }
                        },
                        onError = { msg -> runOnUiThread { errMsg = msg } }
                    )
                }, "MacCamStream").apply { start() }
                onDispose {
                    active = false
                    t.interrupt()
                }
            }

            AtmosphericGlassBackdrop {
                Column(
                    modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${peer.name} Camera", color = AirGlassTokens.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GlassActionPill("Snap to Phone", primary = true, enabled = lastJpeg != null, icon = Icons.Rounded.CameraAlt) {
                                val bytes = lastJpeg ?: return@GlassActionPill
                                val dir = File(BridgeConfig.getRootDir(), "AirBridgeDrop").apply { mkdirs() }
                                val out = File(dir, "MacCam-${System.currentTimeMillis()}.jpg")
                                out.writeBytes(bytes)
                                if (!BridgeConfig.isDropHiddenFromGallery(this@MacCameraActivity)) {
                                    MediaScannerConnection.scanFile(this@MacCameraActivity, arrayOf(out.absolutePath), null, null)
                                }
                                Toast.makeText(this@MacCameraActivity, "Saved ${out.name}", Toast.LENGTH_SHORT).show()
                            }
                            GlassActionPill("Close", primary = false) { finish() }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
                        val bmp = frameBitmap
                        if (bmp != null) {
                            Image(bitmap = bmp, contentDescription = "Mac Camera", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        } else {
                            Text(errMsg ?: "Starting Mac camera feed...", color = AirGlassTokens.TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(24.dp))
                        }
                    }
                }
            }
        }
    }
}

class MediaConsentActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wantCam = intent?.getBooleanExtra(S25MediaService.EXTRA_CAMERA, false) ?: false
        val wantMic = intent?.getBooleanExtra(S25MediaService.EXTRA_MIC, false) ?: false
        val facing = intent?.getStringExtra(S25MediaService.EXTRA_FACING) ?: "back"
        val torch = intent?.getBooleanExtra(S25MediaService.EXTRA_TORCH, false) ?: false
        val zoom = intent?.getFloatExtra(S25MediaService.EXTRA_ZOOM, 1.0f) ?: 1.0f

        setContent {
            AtmosphericGlassBackdrop {
                Box(modifier = Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .frostedGlass(RoundedCornerShape(22.dp), fill = AirGlassTokens.GlassFillElevated, topGlowRadiusDp = 22.dp)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text("Mac Requests Live Media", color = AirGlassTokens.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = buildList {
                                if (wantCam) add("Galaxy S25 Camera ($facing)")
                                if (wantMic) add("Galaxy S25 Microphone")
                            }.joinToString(" + ").ifEmpty { "Media Stream" },
                            color = AirGlassTokens.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "You can stop sharing anytime from the persistent notification or Continuity tab.",
                            color = AirGlassTokens.TextSecondary,
                            fontSize = 12.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassActionPill("Allow Stream", primary = true) {
                                S25MediaService.updateStreams(this@MediaConsentActivity, wantCam, wantMic, facing, torch, zoom)
                                finish()
                            }
                            GlassActionPill("Cancel", primary = false) { finish() }
                        }
                    }
                }
            }
        }
    }
}
