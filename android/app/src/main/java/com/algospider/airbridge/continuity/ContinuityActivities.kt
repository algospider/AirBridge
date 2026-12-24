package com.algospider.airbridge.continuity

import android.app.Activity
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.inputmethodservice.InputMethodService
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
import android.provider.Telephony
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.telephony.TelephonyManager
import android.util.Base64
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.algospider.airbridge.AirBridgeApp
import com.algospider.airbridge.R
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.net.MacApiClient
import com.algospider.airbridge.ui.theme.AirGlassTokens
import com.algospider.airbridge.ui.theme.AtmosphericGlassBackdrop
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class ClipboardRelayActivity : Activity() {
    private var handled = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !handled) {
            handled = true
            val item = ContinuityHub.readAndPushCurrentClipboard(this, force = true)
            val msg = when {
                item == null -> "Clipboard empty"
                item.kind == "image" -> "Image clipboard sent to Mac"
                else -> "Sent to Mac: ${item.text.take(36)}"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}

class ClipboardSyncTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            label = getString(R.string.tile_clip_label)
            subtitle = BridgeConfig.getMacPeer(this@ClipboardSyncTileService).name.ifBlank { "Mac" }
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ClipboardRelayActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                44,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}

class AirBridgeClipboardIme : InputMethodService() {
    private var pasteBtn: TextView? = null
    private var clipListener: ClipboardManager.OnPrimaryClipChangedListener? = null

    override fun onCreateInputView(): View {
        val root = layoutInflater.inflate(R.layout.ime_clipboard_bar, null)
        pasteBtn = root.findViewById(R.id.ime_paste_btn)
        root.findViewById<TextView>(R.id.ime_send_btn).setOnClickListener {
            val item = ContinuityHub.readAndPushCurrentClipboard(this, force = true)
            Toast.makeText(this, if (item != null) "Sent to Mac" else "Clipboard empty", Toast.LENGTH_SHORT).show()
        }
        root.findViewById<TextView>(R.id.ime_switch_btn).setOnClickListener {
            if (!switchToPreviousInputMethod()) {
                getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
            }
        }
        pasteBtn?.setOnClickListener {
            val latest = ContinuityHub.state.value.latestClipboard
            if (latest != null && latest.text.isNotEmpty()) {
                currentInputConnection?.commitText(latest.text, 1)
            } else {
                val cm = getSystemService(ClipboardManager::class.java)
                val clipTxt = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
                if (!clipTxt.isNullOrEmpty()) {
                    currentInputConnection?.commitText(clipTxt, 1)
                }
            }
        }
        refreshPreview()
        return root
    }

    override fun onStartInputView(info: android.view.inputmethod.EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        ContinuityHub.readAndPushCurrentClipboard(this, force = false)
        refreshPreview()
        if (clipListener == null) {
            val cm = getSystemService(ClipboardManager::class.java)
            val l = ClipboardManager.OnPrimaryClipChangedListener {
                ContinuityHub.readAndPushCurrentClipboard(this, force = false)
                refreshPreview()
            }
            cm?.addPrimaryClipChangedListener(l)
            clipListener = l
        }
    }

    override fun onDestroy() {
        clipListener?.let { getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(it) }
        clipListener = null
        super.onDestroy()
    }

    private fun refreshPreview() {
        val latest = ContinuityHub.state.value.latestClipboard
        pasteBtn?.text = when {
            latest == null -> "Tap to paste latest Mac / S25 clip"
            latest.kind == "image" -> "[Image from ${latest.origin}]"
            else -> "Paste (${latest.origin}): ${latest.text.take(80)}"
        }
    }
}

class ShareReceiverActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val peer = BridgeConfig.getMacPeer(this)
        if (!peer.isConfigured) {
            Toast.makeText(this, "Pair AirBridge with your Mac first", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val act = intent?.action
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        val subject = intent?.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty()

        @Suppress("DEPRECATION")
        val singleUri = intent?.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        @Suppress("DEPRECATION")
        val multiUris = intent?.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)

        val uris = when {
            act == Intent.ACTION_SEND && singleUri != null -> listOf(singleUri)
            act == Intent.ACTION_SEND_MULTIPLE && !multiUris.isNullOrEmpty() -> multiUris
            else -> emptyList()
        }

        if (uris.isNotEmpty()) {
            val token = BridgeConfig.getOrCreateToken(this)
            Thread {
                var uploaded = 0
                var lastPath = ""
                for (u in uris) {
                    try {
                        val name = resolveDisplayName(u)
                        MacApiClient.uploadUri(this, peer, token, u, "Downloads/AirBridgeDrop")
                        lastPath = "Downloads/AirBridgeDrop/$name"
                        uploaded++
                    } catch (_: Throwable) {
                    }
                }
                if (uploaded > 0) {
                    ContinuityHub.sendEventToMac(
                        this,
                        "handoff",
                        JSONObject()
                            .put("origin", "phone")
                            .put("kind", "file")
                            .put("filePath", lastPath)
                            .put("title", "$uploaded file(s) from Galaxy S25")
                            .put("tsMs", System.currentTimeMillis())
                    )
                }
                runOnUiThread {
                    Toast.makeText(
                        this,
                        if (uploaded > 0) "AirDropped $uploaded file(s) to Mac" else "AirDrop to Mac failed",
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                }
            }.start()
            return
        }

        if (!text.isNullOrBlank()) {
            ContinuityHub.pushHandoffToMac(this, text, subject)
            val hash = ContinuityModels.computeTextHash(text)
            ContinuityHub.sendClipboardItemToMac(
                this,
                ClipboardItem("phone", "text", text, "", "text/plain", hash, System.currentTimeMillis())
            )
            Toast.makeText(this, "Sent to Mac (${peer.name})", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun resolveDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0).orEmpty().ifBlank { "shared_${System.currentTimeMillis()}" }
        }
        return "shared_${System.currentTimeMillis()}"
    }
}

class ContinuityCameraActivity : ComponentActivity() {
    private var outputFile: File? = null
    private var mode: String = "photo"
    private var reqId: String = ""

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = outputFile
        if (!success || file == null || !file.exists()) {
            Toast.makeText(this, "Capture cancelled", Toast.LENGTH_SHORT).show()
            finish()
            return@registerForActivityResult
        }
        Thread {
            try {
                val bmp = BitmapFactory.decodeFile(file.absolutePath)
                if (bmp != null) {
                    val processed = if (mode == "document") enhanceDocumentContrast(bmp) else bmp
                    val out = ByteArrayOutputStream()
                    processed.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    val bytes = out.toByteArray()
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    ContinuityHub.sendEventToMac(
                        this,
                        "camera_capture",
                        JSONObject()
                            .put("requestId", reqId)
                            .put("mode", mode)
                            .put("mime", "image/jpeg")
                            .put("imageBase64", b64)
                    )
                    runOnUiThread {
                        Toast.makeText(this, "Sent ${if (mode == "document") "scan" else "photo"} to Mac", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (_: Throwable) {
            } finally {
                file.delete()
                runOnUiThread { finish() }
            }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent?.getStringExtra("mode") ?: "photo"
        reqId = intent?.getStringExtra("requestId") ?: UUID.randomUUID().toString()
        val dir = File(cacheDir, "continuity_camera").apply { mkdirs() }
        val file = File(dir, "cap_${System.currentTimeMillis()}.jpg")
        outputFile = file
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        cameraLauncher.launch(uri)
    }

    private fun enhanceDocumentContrast(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val cm = ColorMatrix()
        cm.setSaturation(0f)
        val contrast = 1.45f
        val translate = (-0.5f * contrast + 0.5f) * 255f
        val cMat = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, translate,
                0f, contrast, 0f, 0f, translate,
                0f, 0f, contrast, 0f, translate,
                0f, 0f, 0f, 1f, 0f
            )
        )
        cm.postConcat(cMat)
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(cm) }
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }
}

class RingAlarmActivity : ComponentActivity() {
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null

    private val stopReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            stopAlarmAndFinish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        activeInstance = this

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(stopReceiver, android.content.IntentFilter(ACTION_STOP_RING), RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(stopReceiver, android.content.IntentFilter(ACTION_STOP_RING))
        }

        ContinuityHub.updateState { it.copy(ringingActive = true) }
        startAlarm()

        setContent {
            AtmosphericGlassBackdrop {
                Box(
                    modifier = Modifier.fillMaxSize().padding(28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(AirGlassTokens.GlassFillElevated, RoundedCornerShape(24.dp))
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text("Find My Galaxy S25", color = AirGlassTokens.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("AirBridge is ringing this phone from your Mac", color = AirGlassTokens.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Button(
                            onClick = { stopAlarmAndFinish() },
                            colors = ButtonDefaults.buttonColors(containerColor = AirGlassTokens.Accent, contentColor = AirGlassTokens.AccentOnFill),
                            shape = RoundedCornerShape(99.dp)
                        ) {
                            Text("Stop Ringing", modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }

    private fun startAlarm() {
        try {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            val rt = RingtoneManager.getRingtone(this, uri)
            rt.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                rt.isLooping = true
            }
            rt.play()
            ringtone = rt
        } catch (_: Throwable) {
        }
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                getSystemService(VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Vibrator::class.java)
            }
            vib?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
            vibrator = vib
        } catch (_: Throwable) {
        }
    }

    private fun stopAlarmAndFinish() {
        try {
            ringtone?.stop()
            vibrator?.cancel()
        } catch (_: Throwable) {
        }
        ContinuityHub.updateState { it.copy(ringingActive = false) }
        finish()
    }

    override fun onDestroy() {
        try {
            ringtone?.stop()
            vibrator?.cancel()
            unregisterReceiver(stopReceiver)
        } catch (_: Throwable) {
        }
        if (activeInstance === this) activeInstance = null
        ContinuityHub.updateState { it.copy(ringingActive = false) }
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP_RING = "com.algospider.airbridge.ACTION_STOP_RING"
        @Volatile
        private var activeInstance: RingAlarmActivity? = null

        fun startRing(context: Context) {
            val i = Intent(context, RingAlarmActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            context.startActivity(i)
        }

        fun stopRing(context: Context) {
            context.sendBroadcast(Intent(ACTION_STOP_RING).setPackage(context.packageName))
            activeInstance?.let {
                try {
                    it.stopAlarmAndFinish()
                } catch (_: Throwable) {
                }
            }
        }
    }
}

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isEmpty()) return
        val sender = messages[0].originatingAddress.orEmpty()
        val body = messages.joinToString("") { it.messageBody.orEmpty() }
        ContinuityHub.sendEventToMac(
            context,
            "sms_received",
            JSONObject()
                .put("address", sender)
                .put("displayName", SmsBridge.lookupContactName(context, sender))
                .put("body", body)
                .put("type", 1)
                .put("dateMs", System.currentTimeMillis())
        )
    }
}

class CallStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty()
        val mapped = when (state) {
            TelephonyManager.EXTRA_STATE_RINGING -> "ringing"
            TelephonyManager.EXTRA_STATE_OFFHOOK -> "offhook"
            else -> "idle"
        }
        val display = if (number.isNotBlank()) SmsBridge.lookupContactName(context, number) else ""
        ContinuityHub.sendEventToMac(
            context,
            "call_state",
            JSONObject()
                .put("state", mapped)
                .put("number", number)
                .put("displayName", display)
                .put("tsMs", System.currentTimeMillis())
        )
    }
}

object HandoffDispatcher {
    fun deliverFromMac(context: Context, url: String, text: String, title: String) {
        ContinuityHub.recordMacHandoff(
            HandoffItem(
                origin = "mac",
                kind = if (url.isNotBlank()) "url" else "text",
                url = url,
                text = text,
                title = title,
                tsMs = System.currentTimeMillis()
            )
        )
        if (url.isNotBlank()) {
            val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val pi = PendingIntent.getActivity(
                context,
                91,
                viewIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif = NotificationCompat.Builder(context, AirBridgeApp.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_bridge_tile)
                .setContentTitle(title.ifBlank { "Handoff from Mac" })
                .setContentText(url)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(pi)
                .build()
            context.getSystemService(NotificationManager::class.java)?.notify(9101, notif)
        } else if (text.isNotBlank()) {
            ContinuityHub.applyClipboardFromMac(
                context,
                JSONObject().put("origin", "mac").put("kind", "text").put("text", text)
            )
        }
    }
}
