package com.algospider.airbridge.continuity

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class AirBridgeControlService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        ContinuityHub.refreshPermissions(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only used for touch gesture injection and global navigation actions on demand.
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        ContinuityHub.refreshPermissions(this)
        super.onDestroy()
    }

    private fun screenSizePx(): Pair<Float, Float> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            b.width().toFloat().coerceAtLeast(1f) to b.height().toFloat().coerceAtLeast(1f)
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.toFloat().coerceAtLeast(1f) to dm.heightPixels.toFloat().coerceAtLeast(1f)
        }
    }

    private fun dispatchPath(path: Path, durationMs: Long): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(10L, 1200L))
        val desc = GestureDescription.Builder().addStroke(stroke).build()
        val latch = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        Handler(Looper.getMainLooper()).post {
            val dispatched = dispatchGesture(
                desc,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        ok.set(true)
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        ok.set(false)
                        latch.countDown()
                    }
                },
                null
            )
            if (!dispatched) latch.countDown()
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
        return ok.get()
    }

    fun executeAction(
        action: String,
        nx: Float = 0.5f,
        ny: Float = 0.5f,
        nx2: Float = 0.5f,
        ny2: Float = 0.5f,
        dx: Float = 0f,
        dy: Float = 0f,
        text: String = ""
    ): Pair<Boolean, String> {
        val (w, h) = screenSizePx()
        val px = (nx.coerceIn(0f, 1f) * w).coerceIn(1f, w - 1f)
        val py = (ny.coerceIn(0f, 1f) * h).coerceIn(1f, h - 1f)

        return when (action) {
            "tap", "click" -> {
                val p = Path().apply { moveTo(px, py) }
                dispatchPath(p, 20L) to "tap"
            }
            "double_tap", "double_click" -> {
                val p1 = Path().apply { moveTo(px, py) }
                val ok1 = dispatchPath(p1, 18L)
                val p2 = Path().apply { moveTo(px, py) }
                val ok2 = dispatchPath(p2, 18L)
                (ok1 && ok2) to "double_tap"
            }
            "long_press" -> {
                val p = Path().apply { moveTo(px, py) }
                dispatchPath(p, 580L) to "long_press"
            }
            "swipe", "drag" -> {
                val px2 = (nx2.coerceIn(0f, 1f) * w).coerceIn(1f, w - 1f)
                val py2 = (ny2.coerceIn(0f, 1f) * h).coerceIn(1f, h - 1f)
                val p = Path().apply {
                    moveTo(px, py)
                    lineTo(px2, py2)
                }
                dispatchPath(p, 240L) to "swipe"
            }
            "scroll" -> {
                // Convert Mac wheel deltas into touch swipe around pointer (natural scroll direction)
                val stepY = (dy * 3.5f).coerceIn(-h * 0.45f, h * 0.45f)
                val stepX = (dx * 3.5f).coerceIn(-w * 0.45f, w * 0.45f)
                val ex = (px + stepX).coerceIn(1f, w - 1f)
                val ey = (py + stepY).coerceIn(1f, h - 1f)
                val p = Path().apply {
                    moveTo(px, py)
                    lineTo(ex, ey)
                }
                dispatchPath(p, 160L) to "scroll"
            }
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK) to "back"
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME) to "home"
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS) to "recents"
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS) to "notifications"
            "lock" -> performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) to "lock"
            "text" -> injectText(text) to "text"
            else -> false to "Unknown action: $action"
        }
    }

    private fun injectText(text: String): Boolean {
        if (text.isEmpty()) return true
        val focus = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focus != null && focus.isEditable) {
            val existing = focus.text?.toString().orEmpty()
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, existing + text)
            }
            if (focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                return true
            }
        }
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("AirBridge", text))
        return focus?.performAction(AccessibilityNodeInfo.ACTION_PASTE) == true
    }

    companion object {
        @Volatile
        private var instance: AirBridgeControlService? = null

        val isConnected: Boolean
            get() = instance != null

        fun performRemoteInput(
            action: String,
            x: Float = 0.5f,
            y: Float = 0.5f,
            x2: Float = 0.5f,
            y2: Float = 0.5f,
            dx: Float = 0f,
            dy: Float = 0f,
            text: String = ""
        ): Pair<Boolean, String> {
            val inst = instance ?: return false to "ACCESSIBILITY_REQUIRED"
            return inst.executeAction(action, x, y, x2, y2, dx, dy, text)
        }
    }
}
