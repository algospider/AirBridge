package com.algospider.airbridge.continuity

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.ImageReader
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.algospider.airbridge.AirBridgeApp
import com.algospider.airbridge.MainActivity
import com.algospider.airbridge.R
import com.algospider.airbridge.config.BridgeConfig
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class S25MediaService : Service() {

    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var sensorOrientation = 90
    private var sensorRect: android.graphics.Rect? = null
    private var maxZoom = 4.0f
    private var currentFacing = "back"
    private var currentTorch = false
    private var currentZoom = 1.0f

    private val micRunning = AtomicBoolean(false)
    private var micThread: Thread? = null
    private val macMicListening = AtomicBoolean(false)
    private var macMicThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ALL -> {
                stopAllAndExit()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MAC_MIC -> {
                val enable = intent.getBooleanExtra(EXTRA_MAC_MIC, !macMicListening.get())
                if (enable) startMacMicPlayback() else stopMacMicPlayback()
                updateForegroundNotification()
                maybeStopSelf()
                return START_NOT_STICKY
            }
        }

        val wantCam = intent?.getBooleanExtra(EXTRA_CAMERA, currentCameraEnabled()) ?: false
        val wantMic = intent?.getBooleanExtra(EXTRA_MIC, micRunning.get()) ?: false
        val facing = intent?.getStringExtra(EXTRA_FACING) ?: currentFacing
        val torch = intent?.getBooleanExtra(EXTRA_TORCH, currentTorch) ?: currentTorch
        val zoom = (intent?.getFloatExtra(EXTRA_ZOOM, currentZoom) ?: currentZoom).coerceIn(1.0f, 4.0f)
        val wantMacMic = intent?.getBooleanExtra(EXTRA_MAC_MIC, macMicListening.get()) ?: macMicListening.get()

        val hasCamPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val hasMicPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val startCam = wantCam && hasCamPerm
        val startMic = wantMic && hasMicPerm

        if (!startCam && !startMic && !wantMacMic) {
            stopAllAndExit()
            return START_NOT_STICKY
        }

        promoteForeground(startCam, startMic)

        if (startCam) {
            if (cameraDevice == null || facing != currentFacing) {
                currentFacing = facing
                currentTorch = torch
                currentZoom = zoom
                openCameraStream(facing)
            } else if (torch != currentTorch || kotlin.math.abs(zoom - currentZoom) > 0.05f) {
                currentTorch = torch
                currentZoom = zoom
                applyRepeatingPreview()
            }
        } else {
            closeCameraStream()
        }

        if (startMic) {
            startPhoneMicCapture()
        } else {
            stopPhoneMicCapture()
        }

        if (wantMacMic) {
            startMacMicPlayback()
        } else {
            stopMacMicPlayback()
        }

        syncUiState()
        updateForegroundNotification()
        return START_NOT_STICKY
    }

    private fun promoteForeground(hasCam: Boolean, hasMic: Boolean) {
        val notif = buildNotification(hasCam, hasMic, macMicListening.get())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var type = 0
            if (hasCam) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (hasMic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (type == 0) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            startForeground(NOTIF_ID, notif, type)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateForegroundNotification() {
        val nm = getSystemService(android.app.NotificationManager::class.java) ?: return
        nm.notify(NOTIF_ID, buildNotification(currentCameraEnabled(), micRunning.get(), macMicListening.get()))
    }

    private fun buildNotification(cam: Boolean, mic: Boolean, macMic: Boolean): Notification {
        val openPi = PendingIntent.getActivity(
            this,
            51,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this,
            52,
            Intent(this, S25MediaService::class.java).setAction(ACTION_STOP_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val activeParts = buildList {
            if (cam) add("Camera ($currentFacing)")
            if (mic) add("S25 Mic -> Mac")
            if (macMic) add("Mac Mic -> S25")
        }.ifEmpty { listOf("Media Stream") }

        return NotificationCompat.Builder(this, AirBridgeApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bridge_tile)
            .setContentTitle("AirBridge Cross-Device Media Live")
            .setContentText(activeParts.joinToString(" · "))
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "Stop All", stopPi)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun openCameraStream(facing: String) {
        closeCameraStream()
        val thread = HandlerThread("AirBridge-Cam2").apply { start() }
        camThread = thread
        val handler = Handler(thread.looper)
        camHandler = handler

        val cm = getSystemService(CameraManager::class.java) ?: return
        val targetLens = if (facing == "front") CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        var chosenId: String? = null
        var chosenWidth = 1280
        var chosenHeight = 720
        for (id in cm.cameraIdList) {
            val chars = cm.getCameraCharacteristics(id)
            if (chars.get(CameraCharacteristics.LENS_FACING) == targetLens) {
                chosenId = id
                sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
                sensorRect = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                maxZoom = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 4.0f).coerceAtLeast(1.0f)
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = map?.getOutputSizes(ImageFormat.JPEG).orEmpty()
                val best = sizes
                    .filter { it.width <= 1280 && it.height <= 960 && it.width >= 640 && it.height >= 480 }
                    .maxByOrNull { it.width * it.height }
                    ?: sizes.minByOrNull { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720) }
                if (best != null) {
                    chosenWidth = best.width
                    chosenHeight = best.height
                }
                break
            }
        }
        val camId = chosenId ?: cm.cameraIdList.firstOrNull() ?: return

        val reader = ImageReader.newInstance(chosenWidth, chosenHeight, ImageFormat.JPEG, 2)
        reader.setOnImageAvailableListener({ r ->
            val img = try {
                r.acquireLatestImage()
            } catch (_: Throwable) {
                null
            } ?: return@setOnImageAvailableListener
            try {
                val buf = img.planes[0].buffer
                val raw = ByteArray(buf.remaining())
                buf.get(raw)
                val upright = rotateJpegIfNeeded(raw, sensorOrientation, currentFacing == "front")
                latestFrame = upright
                frameLock.withLock {
                    frameSeq++
                    frameCondition.signalAll()
                }
            } catch (_: Throwable) {
            } finally {
                img.close()
            }
        }, handler)
        imageReader = reader

        cm.openCamera(camId, object : CameraDevice.StateCallback() {
            override fun onOpened(device: CameraDevice) {
                cameraDevice = device
                try {
                    @Suppress("DEPRECATION")
                    device.createCaptureSession(
                        listOf(reader.surface),
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(session: CameraCaptureSession) {
                                captureSession = session
                                applyRepeatingPreview()
                            }

                            override fun onConfigureFailed(session: CameraCaptureSession) {
                                closeCameraStream()
                            }
                        },
                        handler
                    )
                } catch (_: Throwable) {
                    closeCameraStream()
                }
            }

            override fun onDisconnected(device: CameraDevice) {
                device.close()
                if (cameraDevice === device) cameraDevice = null
            }

            override fun onError(device: CameraDevice, error: Int) {
                device.close()
                if (cameraDevice === device) cameraDevice = null
            }
        }, handler)
    }

    private fun applyRepeatingPreview() {
        val dev = cameraDevice ?: return
        val session = captureSession ?: return
        val surface = imageReader?.surface ?: return
        try {
            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                set(CaptureRequest.JPEG_QUALITY, 72.toByte())
                set(
                    CaptureRequest.FLASH_MODE,
                    if (currentTorch && currentFacing == "back") CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
                )
                val active = sensorRect
                val z = currentZoom.coerceIn(1.0f, maxZoom)
                if (active != null && z > 1.05f) {
                    val cropW = (active.width() / z).toInt()
                    val cropH = (active.height() / z).toInt()
                    val left = active.left + (active.width() - cropW) / 2
                    val top = active.top + (active.height() - cropH) / 2
                    set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(left, top, left + cropW, top + cropH))
                } else if (active != null) {
                    set(CaptureRequest.SCALER_CROP_REGION, active)
                }
            }
            session.setRepeatingRequest(req.build(), null, camHandler)
        } catch (_: Throwable) {
        }
    }

    private fun rotateJpegIfNeeded(raw: ByteArray, degrees: Int, mirror: Boolean): ByteArray {
        val normalized = ((degrees % 360) + 360) % 360
        if (normalized == 0 && !mirror) return raw
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return raw
        val matrix = Matrix().apply {
            if (normalized != 0) postRotate(normalized.toFloat())
            if (mirror) postScale(-1f, 1f)
        }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        if (rotated !== bmp) bmp.recycle()
        val out = ByteArrayOutputStream()
        rotated.compress(Bitmap.CompressFormat.JPEG, 76, out)
        rotated.recycle()
        return out.toByteArray()
    }

    private fun closeCameraStream() {
        try {
            captureSession?.close()
        } catch (_: Throwable) {
        }
        captureSession = null
        try {
            cameraDevice?.close()
        } catch (_: Throwable) {
        }
        cameraDevice = null
        try {
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null
        camThread?.quitSafely()
        camThread = null
        camHandler = null
        latestFrame = null
        syncUiState()
    }

    @SuppressLint("MissingPermission")
    private fun startPhoneMicCapture() {
        if (!micRunning.compareAndSet(false, true)) return
        micThread = Thread({
            val sampleRate = 48000
            val minBuf = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                micRunning.set(false)
                syncUiState()
                return@Thread
            }
            val buf = ByteArray(1920) // 20ms at 48kHz 16-bit mono
            try {
                recorder.startRecording()
                while (micRunning.get()) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        val copy = buf.copyOf(read)
                        for (q in micSubscribers) {
                            if (!q.offer(copy)) {
                                q.poll()
                                q.offer(copy)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try {
                    recorder.stop()
                    recorder.release()
                } catch (_: Throwable) {
                }
                micRunning.set(false)
                syncUiState()
            }
        }, "AirBridge-MicCap").apply { start() }
    }

    private fun stopPhoneMicCapture() {
        micRunning.set(false)
        micThread = null
        syncUiState()
    }

    private fun startMacMicPlayback() {
        if (!macMicListening.compareAndSet(false, true)) return
        syncUiState()
        macMicThread = Thread({
            val peer = BridgeConfig.getMacPeer(this)
            val token = BridgeConfig.getOrCreateToken(this)
            if (!peer.isConfigured) {
                macMicListening.set(false)
                syncUiState()
                return@Thread
            }
            val sampleRate = 48000
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minBuf * 2)
                .build()

            var conn: HttpURLConnection? = null
            try {
                conn = (URL("http://${peer.host}:${peer.mediaPort}/mic/stream").openConnection() as HttpURLConnection).apply {
                    setRequestProperty("X-AirBridge-Token", token)
                    connectTimeout = 4000
                    readTimeout = 15000
                }
                if (conn.responseCode >= 300) {
                    macMicListening.set(false)
                    syncUiState()
                    return@Thread
                }
                track.play()
                val buf = ByteArray(3840)
                conn.inputStream.use { ins ->
                    while (macMicListening.get()) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        track.write(buf, 0, n)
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
                macMicListening.set(false)
                syncUiState()
            }
        }, "AirBridge-MacMicPlay").apply { start() }
    }

    private fun stopMacMicPlayback() {
        macMicListening.set(false)
        macMicThread = null
        syncUiState()
    }

    private fun currentCameraEnabled(): Boolean = cameraDevice != null || camThread != null

    private fun syncUiState() {
        val camOn = currentCameraEnabled()
        val micOn = micRunning.get()
        ContinuityHub.updateState {
            it.copy(
                s25CameraStreaming = camOn,
                s25MicStreaming = micOn,
                s25CameraFacing = currentFacing,
                s25Torch = currentTorch,
                s25Zoom = currentZoom,
                macMicListening = macMicListening.get()
            )
        }
        val screenOn = ContinuityHub.state.value.s25ScreenStreaming
        ContinuityHub.sendEventToMac(
            this,
            "media_bridge",
            org.json.JSONObject()
                .put("s25CameraStreaming", camOn)
                .put("s25MicStreaming", micOn)
                .put("s25ScreenStreaming", screenOn)
                .put("facing", currentFacing)
                .put("torch", currentTorch)
                .put("zoom", currentZoom.toDouble())
        )
    }

    private fun maybeStopSelf() {
        if (!currentCameraEnabled() && !micRunning.get() && !macMicListening.get()) {
            stopAllAndExit()
        }
    }

    private fun stopAllAndExit() {
        closeCameraStream()
        stopPhoneMicCapture()
        stopMacMicPlayback()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        closeCameraStream()
        stopPhoneMicCapture()
        stopMacMicPlayback()
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 8790
        const val ACTION_STOP_ALL = "com.algospider.airbridge.MEDIA_STOP_ALL"
        const val ACTION_TOGGLE_MAC_MIC = "com.algospider.airbridge.MEDIA_TOGGLE_MAC_MIC"
        const val EXTRA_CAMERA = "camera"
        const val EXTRA_MIC = "mic"
        const val EXTRA_FACING = "facing"
        const val EXTRA_TORCH = "torch"
        const val EXTRA_ZOOM = "zoom"
        const val EXTRA_MAC_MIC = "macMic"

        @Volatile
        var latestFrame: ByteArray? = null
        @Volatile
        var frameSeq: Long = 0L
        private val frameLock = ReentrantLock()
        private val frameCondition = frameLock.newCondition()

        val micSubscribers = CopyOnWriteArrayList<LinkedBlockingQueue<ByteArray>>()

        fun waitNextFrame(lastSeq: Long, timeoutMs: Long = 1000L): Pair<Long, ByteArray?> {
            frameLock.withLock {
                if (frameSeq == lastSeq) {
                    try {
                        frameCondition.await(timeoutMs, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                    }
                }
                return frameSeq to latestFrame
            }
        }

        fun subscribeMic(): LinkedBlockingQueue<ByteArray> {
            val q = LinkedBlockingQueue<ByteArray>(32)
            micSubscribers.add(q)
            return q
        }

        fun unsubscribeMic(q: LinkedBlockingQueue<ByteArray>) {
            micSubscribers.remove(q)
        }

        fun pollMicChunk(q: LinkedBlockingQueue<ByteArray>): ByteArray? =
            q.poll(400, TimeUnit.MILLISECONDS)

        fun updateStreams(
            context: Context,
            camera: Boolean,
            mic: Boolean,
            facing: String = "back",
            torch: Boolean = false,
            zoom: Float = 1.0f
        ): Boolean {
            if (!camera && !mic && !ContinuityHub.state.value.macMicListening) {
                try {
                    context.startService(Intent(context, S25MediaService::class.java).setAction(ACTION_STOP_ALL))
                } catch (_: Throwable) {
                }
                return true
            }
            val i = Intent(context, S25MediaService::class.java)
                .putExtra(EXTRA_CAMERA, camera)
                .putExtra(EXTRA_MIC, mic)
                .putExtra(EXTRA_FACING, facing)
                .putExtra(EXTRA_TORCH, torch)
                .putExtra(EXTRA_ZOOM, zoom)
            return try {
                context.startForegroundService(i)
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun toggleMacMic(context: Context, enable: Boolean): Boolean {
            val i = Intent(context, S25MediaService::class.java)
                .setAction(ACTION_TOGGLE_MAC_MIC)
                .putExtra(EXTRA_MAC_MIC, enable)
            return try {
                if (enable) context.startForegroundService(i) else context.startService(i)
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun stopAll(context: Context) {
            try {
                context.stopService(Intent(context, S25MediaService::class.java))
            } catch (_: Throwable) {
            }
            try {
                (context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager)?.cancel(NOTIF_ID)
            } catch (_: Throwable) {
            }
            ContinuityHub.updateState {
                it.copy(
                    s25CameraStreaming = false,
                    s25MicStreaming = false,
                    macMicListening = false
                )
            }
        }
    }
}
