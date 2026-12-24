package com.algospider.airbridge.continuity

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import com.algospider.airbridge.AirBridgeApp
import com.algospider.airbridge.MainActivity
import com.algospider.airbridge.R
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class ScreenProjectionConsentActivity : ComponentActivity() {
    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            val svc = Intent(this, S25ScreenService::class.java)
                .setAction(S25ScreenService.ACTION_START_PROJECTION)
                .putExtra(S25ScreenService.EXTRA_RESULT_CODE, res.resultCode)
                .putExtra(S25ScreenService.EXTRA_RESULT_DATA, res.data)
            startForegroundService(svc)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        if (mpm == null) {
            finish()
            return
        }
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }
}

class S25ScreenService : Service() {

    private var capThread: HandlerThread? = null
    private var capHandler: Handler? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    @Volatile
    private var lastFrameMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_PROJECTION) {
            stopProjectionAndExit()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        startCapture(resultCode, data)
        return START_NOT_STICKY
    }

    private fun buildNotification(): Notification {
        val openPi = PendingIntent.getActivity(
            this, 61, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 62, Intent(this, S25ScreenService::class.java).setAction(ACTION_STOP_PROJECTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, AirBridgeApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bridge_tile)
            .setContentTitle("AirBridge Screen Mirror Live")
            .setContentText("Mirroring Galaxy S25 screen to your Mac over Wi-Fi")
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "Stop Mirror", stopPi)
            .build()
    }

    @SuppressLint("WrongConstant")
    private fun startCapture(resultCode: Int, data: Intent) {
        teardownCapture()
        val mpm = getSystemService(MediaProjectionManager::class.java) ?: return
        val proj = mpm.getMediaProjection(resultCode, data) ?: run {
            stopProjectionAndExit()
            return
        }
        val thread = HandlerThread("AirBridge-ScreenCap").apply { start() }
        capThread = thread
        val handler = Handler(thread.looper)
        capHandler = handler

        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopProjectionAndExit()
            }
        }, handler)
        projection = proj

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val (rawW, rawH, densityDpi) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            Triple(b.width().coerceAtLeast(360), b.height().coerceAtLeast(640), resources.configuration.densityDpi)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Triple(dm.widthPixels.coerceAtLeast(360), dm.heightPixels.coerceAtLeast(640), dm.densityDpi)
        }
        val maxEdge = 960.0
        val scale = minOf(1.0, maxEdge / maxOf(rawW, rawH).toDouble())
        val w = ((rawW * scale).toInt() and 1.inv()).coerceAtLeast(320)
        val h = ((rawH * scale).toInt() and 1.inv()).coerceAtLeast(320)

        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            val now = System.currentTimeMillis()
            if (now - lastFrameMs < 38L) { // ~25 FPS cap
                r.acquireLatestImage()?.close()
                return@setOnImageAvailableListener
            }
            val img = try {
                r.acquireLatestImage()
            } catch (_: Throwable) {
                null
            } ?: return@setOnImageAvailableListener
            lastFrameMs = now
            try {
                val plane = img.planes[0]
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val rowPadding = rowStride - pixelStride * w
                val paddedW = w + rowPadding / pixelStride
                val fullBmp = Bitmap.createBitmap(paddedW, h, Bitmap.Config.ARGB_8888)
                fullBmp.copyPixelsFromBuffer(plane.buffer)
                val cropped = if (paddedW != w) Bitmap.createBitmap(fullBmp, 0, 0, w, h) else fullBmp
                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.JPEG, 68, out)
                if (cropped !== fullBmp) cropped.recycle()
                fullBmp.recycle()

                latestFrame = out.toByteArray()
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

        virtualDisplay = proj.createVirtualDisplay(
            "AirBridgeScreen",
            w,
            h,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )

        notifyState(true)
    }

    private fun notifyState(active: Boolean) {
        ContinuityHub.updateState { it.copy(s25ScreenStreaming = active) }
        val s = ContinuityHub.state.value
        ContinuityHub.sendEventToMac(
            this,
            "media_bridge",
            JSONObject()
                .put("s25CameraStreaming", s.s25CameraStreaming)
                .put("s25MicStreaming", s.s25MicStreaming)
                .put("s25ScreenStreaming", active)
                .put("facing", s.s25CameraFacing)
                .put("torch", s.s25Torch)
                .put("zoom", s.s25Zoom.toDouble())
        )
    }

    private fun teardownCapture() {
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null
        try {
            projection?.stop()
        } catch (_: Throwable) {
        }
        projection = null
        capThread?.quitSafely()
        capThread = null
        capHandler = null
        latestFrame = null
    }

    private fun stopProjectionAndExit() {
        teardownCapture()
        notifyState(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        teardownCapture()
        notifyState(false)
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 8792
        const val ACTION_START_PROJECTION = "com.algospider.airbridge.SCREEN_START"
        const val ACTION_STOP_PROJECTION = "com.algospider.airbridge.SCREEN_STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"

        @Volatile
        var latestFrame: ByteArray? = null
        @Volatile
        var frameSeq: Long = 0L
        private val frameLock = ReentrantLock()
        private val frameCondition = frameLock.newCondition()

        fun waitNextFrame(lastSeq: Long, timeoutMs: Long = 800L): Pair<Long, ByteArray?> {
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

        fun promptStart(context: Context): Boolean {
            val i = Intent(context, ScreenProjectionConsentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return try {
                val pi = PendingIntent.getActivity(
                    context, 89, i,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val notif = NotificationCompat.Builder(context, AirBridgeApp.CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_bridge_tile)
                    .setContentTitle("Share Galaxy S25 Screen to Mac")
                    .setContentText("Tap to start wireless screen mirroring (no USB needed)")
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setContentIntent(pi)
                    .build()
                context.getSystemService(NotificationManager::class.java)?.notify(8793, notif)
                context.startActivity(i)
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, S25ScreenService::class.java))
            } catch (_: Throwable) {
            }
            try {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
            } catch (_: Throwable) {
            }
            ContinuityHub.updateState { it.copy(s25ScreenStreaming = false) }
        }
    }
}
