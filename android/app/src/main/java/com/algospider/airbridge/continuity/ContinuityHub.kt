package com.algospider.airbridge.continuity

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.algospider.airbridge.AirBridgeApp
import com.algospider.airbridge.config.BridgeConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

object ContinuityHub {
    private const val MAX_IMAGE_BYTES = 8 * 1024 * 1024
    private val pushExecutor = Executors.newSingleThreadExecutor()
    private val _state = MutableStateFlow(ContinuityUiState())
    val state: StateFlow<ContinuityUiState> = _state.asStateFlow()

    @Volatile
    private var lastAppliedClipHash: String = ""

    fun updateState(transform: (ContinuityUiState) -> ContinuityUiState) {
        _state.update(transform)
    }

    fun refreshPermissions(context: Context) {
        val notifListeners = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        val hasNotifAccess = notifListeners.contains(context.packageName)
        val hasSms = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        val hasContacts = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        val hasPhone = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val hasAccessibility = AirBridgeControlService.isConnected
        val nm = context.getSystemService(NotificationManager::class.java)
        val hasDnd = nm?.isNotificationPolicyAccessGranted == true
        val imm = context.getSystemService(InputMethodManager::class.java)
        val imeEnabled = imm?.enabledInputMethodList?.any { it.packageName == context.packageName } == true

        _state.update {
            it.copy(
                permissions = ContinuityPermissionStatus(
                    notificationAccess = hasNotifAccess,
                    smsAccess = hasSms,
                    contactsAccess = hasContacts,
                    phoneAndCallsAccess = hasPhone,
                    cameraAccess = hasCamera,
                    micAccess = hasMic,
                    accessibilityControl = hasAccessibility,
                    dndPolicyAccess = hasDnd,
                    clipboardImeEnabled = imeEnabled
                )
            )
        }
    }

    fun sendEventToMac(context: Context, eventType: String, payload: JSONObject) {
        val peer = BridgeConfig.getMacPeer(context)
        if (!peer.isConfigured) return
        val token = BridgeConfig.getOrCreateToken(context)
        pushExecutor.execute {
            try {
                val body = JSONObject()
                    .put("type", eventType)
                    .put("payload", payload)
                    .toString()
                    .toByteArray(StandardCharsets.UTF_8)
                val conn = (URL("http://${peer.host}:${peer.port}/api/v1/continuity/event").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("X-AirBridge-Token", token)
                    setRequestProperty("Content-Type", "application/json")
                    setFixedLengthStreamingMode(body.size.toLong())
                    connectTimeout = 2500
                    readTimeout = 6000
                }
                try {
                    conn.outputStream.use { it.write(body) }
                    conn.responseCode
                } finally {
                    conn.disconnect()
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun sendClipboardItemToMac(context: Context, item: ClipboardItem) {
        val obj = JSONObject()
            .put("origin", item.origin)
            .put("kind", item.kind)
            .put("text", item.text)
            .put("imageBase64", item.imageBase64)
            .put("mime", item.mime)
            .put("hash", item.hash)
            .put("tsMs", item.tsMs)
        sendEventToMac(context, "clipboard", obj)
    }

    fun applyClipboardFromMac(context: Context, obj: JSONObject): ClipboardItem {
        val kind = if (obj.optString("kind") == "image") "image" else "text"
        val text = obj.optString("text", "")
        val b64 = obj.optString("imageBase64", "")
        val mime = obj.optString("mime", "text/plain")
        val tsMs = obj.optLong("tsMs", System.currentTimeMillis())

        val hash = obj.optString("hash").ifBlank {
            if (kind == "image" && b64.isNotBlank()) {
                ContinuityModels.computeImageHash(Base64.decode(b64, Base64.DEFAULT))
            } else {
                ContinuityModels.computeTextHash(text)
            }
        }

        val item = ClipboardItem(
            origin = obj.optString("origin", "mac"),
            kind = kind,
            text = text,
            imageBase64 = b64,
            mime = mime,
            hash = hash,
            tsMs = tsMs
        )

        if (hash == lastAppliedClipHash && _state.value.latestClipboard?.hash == hash) {
            return item
        }
        lastAppliedClipHash = hash

        val cm = context.getSystemService(ClipboardManager::class.java)
        if (cm != null) {
            try {
                if (kind == "image" && b64.isNotBlank()) {
                    val bytes = Base64.decode(b64, Base64.DEFAULT)
                    val dir = File(context.cacheDir, "shared_clipboard").apply { mkdirs() }
                    val ext = if (mime.endsWith("jpeg") || mime.endsWith("jpg")) "jpg" else "png"
                    val out = File(dir, "clip_${hash.take(12)}.$ext")
                    out.writeBytes(bytes)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", out)
                    cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "AirBridge Image", uri))
                } else if (text.isNotEmpty()) {
                    cm.setPrimaryClip(ClipData.newPlainText("AirBridge", text))
                }
            } catch (_: Throwable) {
            }
        }

        recordClipboardLocal(item)
        AirBridgeApp.recordTransfer(
            if (kind == "image") "Clipboard Image" else "Clip: ${text.take(28)}",
            "DOWN",
            if (kind == "image") b64.length.toLong() else text.length.toLong()
        )
        return item
    }

    fun readAndPushCurrentClipboard(context: Context, force: Boolean = false): ClipboardItem? {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = try {
            cm.primaryClip
        } catch (_: Throwable) {
            null
        } ?: return null
        if (clip.itemCount <= 0) return null

        val desc = clip.description
        val item0 = clip.getItemAt(0)
        val uri = item0.uri

        if (uri != null && (desc.hasMimeType("image/*") || (context.contentResolver.getType(uri)?.startsWith("image/") == true))) {
            val encoded = encodeImageUriToBase64(context, uri)
            if (encoded != null) {
                val (rawBytes, mime) = encoded
                val hash = ContinuityModels.computeImageHash(rawBytes)
                if (!force && hash == lastAppliedClipHash) return _state.value.latestClipboard
                lastAppliedClipHash = hash
                val b64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
                val clipItem = ClipboardItem(
                    origin = "phone",
                    kind = "image",
                    imageBase64 = b64,
                    mime = mime,
                    hash = hash,
                    tsMs = System.currentTimeMillis()
                )
                recordClipboardLocal(clipItem)
                sendClipboardItemToMac(context, clipItem)
                AirBridgeApp.recordTransfer("Clipboard Image", "UP", rawBytes.size.toLong())
                return clipItem
            }
        }

        val text = item0.coerceToText(context)?.toString().orEmpty()
        if (text.isBlank()) return null
        val hash = ContinuityModels.computeTextHash(text)
        if (!force && hash == lastAppliedClipHash) return _state.value.latestClipboard
        lastAppliedClipHash = hash
        val clipItem = ClipboardItem(
            origin = "phone",
            kind = "text",
            text = text,
            mime = "text/plain",
            hash = hash,
            tsMs = System.currentTimeMillis()
        )
        recordClipboardLocal(clipItem)
        sendClipboardItemToMac(context, clipItem)
        AirBridgeApp.recordTransfer("Clip: ${text.take(28)}", "UP", text.length.toLong())
        return clipItem
    }

    fun pasteItemToPhoneClipboard(context: Context, item: ClipboardItem) {
        lastAppliedClipHash = item.hash
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        if (item.kind == "image" && item.imageBase64.isNotBlank()) {
            val bytes = Base64.decode(item.imageBase64, Base64.DEFAULT)
            val dir = File(context.cacheDir, "shared_clipboard").apply { mkdirs() }
            val out = File(dir, "clip_${item.hash.take(12)}.png")
            out.writeBytes(bytes)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", out)
            cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "AirBridge Image", uri))
        } else if (item.text.isNotEmpty()) {
            cm.setPrimaryClip(ClipData.newPlainText("AirBridge", item.text))
        }
    }

    private fun recordClipboardLocal(item: ClipboardItem) {
        _state.update { cur ->
            val updated = (listOf(item) + cur.clipboardHistory.filterNot { it.hash == item.hash }).take(20)
            cur.copy(latestClipboard = item, clipboardHistory = updated)
        }
    }

    private fun encodeImageUriToBase64(context: Context, uri: Uri): Pair<ByteArray, String>? {
        return try {
            val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            if (raw.size <= MAX_IMAGE_BYTES) {
                val mime = context.contentResolver.getType(uri) ?: "image/png"
                return raw to mime
            }
            val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
            val scale = minOf(1f, 1600f / maxOf(bmp.width, bmp.height).toFloat())
            val target = if (scale < 1f) {
                Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
            } else {
                bmp
            }
            val out = ByteArrayOutputStream()
            target.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray() to "image/jpeg"
        } catch (_: Throwable) {
            null
        }
    }

    fun recordMacHandoff(item: HandoffItem) {
        _state.update { it.copy(lastHandoff = item) }
    }

    fun pullMacClipboardAndTelemetry(context: Context) {
        val peer = BridgeConfig.getMacPeer(context)
        if (!peer.isConfigured) return
        val token = BridgeConfig.getOrCreateToken(context)
        pushExecutor.execute {
            try {
                val infoConn = (URL("http://${peer.host}:${peer.port}/api/v1/mac/info").openConnection() as HttpURLConnection).apply {
                    setRequestProperty("X-AirBridge-Token", token)
                    connectTimeout = 2500
                    readTimeout = 4000
                }
                try {
                    if (infoConn.responseCode == 200) {
                        val info = JSONObject(infoConn.inputStream.bufferedReader().readText())
                        _state.update {
                            it.copy(
                                macBatteryLevel = info.optInt("batteryLevel", -1),
                                macBatteryCharging = info.optBoolean("batteryCharging", false),
                                macHasBattery = info.optBoolean("hasBattery", false),
                                macPlatform = info.optString("platform", "macOS"),
                                macFreeBytes = info.optLong("freeBytes", 0L),
                                macTotalBytes = info.optLong("totalBytes", 0L)
                            )
                        }
                    }
                } finally {
                    infoConn.disconnect()
                }
            } catch (_: Throwable) {
            }
            try {
                val clipConn = (URL("http://${peer.host}:${peer.port}/api/v1/continuity/clipboard").openConnection() as HttpURLConnection).apply {
                    setRequestProperty("X-AirBridge-Token", token)
                    connectTimeout = 2500
                    readTimeout = 4000
                }
                try {
                    if (clipConn.responseCode == 200) {
                        val json = JSONObject(clipConn.inputStream.bufferedReader().readText())
                        val clip = json.optJSONObject("clipboard")
                        if (clip != null) {
                            applyClipboardFromMac(context, clip)
                        }
                    }
                } finally {
                    clipConn.disconnect()
                }
            } catch (_: Throwable) {
            }
            try {
                val noteConn = (URL("http://${peer.host}:${peer.port}/api/v1/continuity/note").openConnection() as HttpURLConnection).apply {
                    setRequestProperty("X-AirBridge-Token", token)
                    connectTimeout = 2500
                    readTimeout = 4000
                }
                try {
                    if (noteConn.responseCode == 200) {
                        val note = JSONObject(noteConn.inputStream.bufferedReader().readText()).optJSONObject("note")
                        if (note != null) {
                            updateSharedNote(
                                context,
                                note.optString("origin", "mac"),
                                note.optString("text", ""),
                                note.optLong("tsMs", System.currentTimeMillis()),
                                pushToMac = false
                            )
                        }
                    }
                } finally {
                    noteConn.disconnect()
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun updateSharedNote(
        context: Context,
        origin: String,
        text: String,
        tsMs: Long = System.currentTimeMillis(),
        pushToMac: Boolean = true
    ) {
        _state.update {
            it.copy(sharedNote = text, sharedNoteOrigin = origin, sharedNoteTsMs = tsMs)
        }
        if (pushToMac) {
            sendEventToMac(
                context,
                "note",
                JSONObject().put("origin", origin).put("text", text).put("tsMs", tsMs)
            )
        }
    }

    fun sendMacRemoteCommand(context: Context, command: String) {
        val peer = BridgeConfig.getMacPeer(context)
        if (!peer.isConfigured) return
        val token = BridgeConfig.getOrCreateToken(context)
        pushExecutor.execute {
            try {
                val bytes = JSONObject().put("command", command).toString().toByteArray(StandardCharsets.UTF_8)
                val conn = (URL("http://${peer.host}:${peer.mediaPort}/remote").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("X-AirBridge-Token", token)
                    setRequestProperty("Content-Type", "application/json")
                    setFixedLengthStreamingMode(bytes.size.toLong())
                    connectTimeout = 2000
                    readTimeout = 3000
                }
                try {
                    conn.outputStream.use { it.write(bytes) }
                    conn.responseCode
                } finally {
                    conn.disconnect()
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun pushPhoneTelemetry(context: Context) {
        val (batLevel, charging) = BridgeConfig.getBatteryInfo(context)
        val nm = context.getSystemService(NotificationManager::class.java)
        val dndOn = nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        val payload = JSONObject()
            .put("batteryLevel", batLevel)
            .put("batteryCharging", charging)
            .put("dndEnabled", dndOn)
            .put("tsMs", System.currentTimeMillis())
        sendEventToMac(context, "telemetry", payload)
    }

    fun pushHandoffToMac(context: Context, textOrUrl: String, title: String = "") {
        val url = ContinuityModels.extractFirstUrl(textOrUrl)
        val kind = if (url.isNotEmpty()) "url" else "text"
        val payload = JSONObject()
            .put("origin", "phone")
            .put("kind", kind)
            .put("url", url)
            .put("text", textOrUrl)
            .put("title", title)
            .put("tsMs", System.currentTimeMillis())
        sendEventToMac(context, "handoff", payload)
    }

    fun pingMac(context: Context) {
        sendEventToMac(
            context,
            "ping_mac",
            JSONObject().put("from", android.os.Build.MODEL).put("tsMs", System.currentTimeMillis())
        )
    }

    fun clipboardHistoryJson(): JSONArray {
        val arr = JSONArray()
        for (c in _state.value.clipboardHistory) {
            arr.put(
                JSONObject()
                    .put("origin", c.origin)
                    .put("kind", c.kind)
                    .put("text", c.text)
                    .put("mime", c.mime)
                    .put("hash", c.hash)
                    .put("tsMs", c.tsMs)
            )
        }
        return arr
    }
}
