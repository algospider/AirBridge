package com.algospider.airbridge.continuity

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

data class ClipboardItem(
    val origin: String = "phone",
    val kind: String = "text",
    val text: String = "",
    val imageBase64: String = "",
    val mime: String = "text/plain",
    val hash: String = "",
    val tsMs: Long = 0L
)

data class NotificationActionInfo(
    val index: Int,
    val title: String,
    val hasRemoteInput: Boolean,
    val remoteInputLabel: String = ""
)

data class MirroredNotification(
    val key: String,
    val pkg: String,
    val appName: String,
    val title: String,
    val text: String,
    val bigText: String = "",
    val subText: String = "",
    val postTime: Long = 0L,
    val clearable: Boolean = true,
    val isOngoing: Boolean = false,
    val actions: List<NotificationActionInfo> = emptyList(),
    val appIconBase64: String = ""
)

data class SmsThreadItem(
    val threadId: Long,
    val address: String,
    val displayName: String,
    val snippet: String,
    val dateMs: Long,
    val unreadCount: Int
)

data class SmsMessageItem(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val dateMs: Long,
    val type: Int // 1 = received, 2 = sent
)

data class CallLogItem(
    val id: Long,
    val number: String,
    val name: String,
    val type: String, // INCOMING, OUTGOING, MISSED, REJECTED
    val dateMs: Long,
    val durationSec: Long
)

data class ContactItem(
    val name: String,
    val number: String,
    val label: String = ""
)

data class HandoffItem(
    val origin: String = "mac",
    val kind: String = "url",
    val url: String = "",
    val text: String = "",
    val title: String = "",
    val tsMs: Long = 0L
)

data class ContinuityPermissionStatus(
    val notificationAccess: Boolean = false,
    val smsAccess: Boolean = false,
    val contactsAccess: Boolean = false,
    val phoneAndCallsAccess: Boolean = false,
    val cameraAccess: Boolean = false,
    val micAccess: Boolean = false,
    val accessibilityControl: Boolean = false,
    val dndPolicyAccess: Boolean = false,
    val clipboardImeEnabled: Boolean = false
)

data class ContinuityUiState(
    val latestClipboard: ClipboardItem? = null,
    val clipboardHistory: List<ClipboardItem> = emptyList(),
    val lastHandoff: HandoffItem? = null,
    val activeNotificationsCount: Int = 0,
    val ringingActive: Boolean = false,
    val s25CameraStreaming: Boolean = false,
    val s25MicStreaming: Boolean = false,
    val s25ScreenStreaming: Boolean = false,
    val s25CameraFacing: String = "back",
    val s25Torch: Boolean = false,
    val s25Zoom: Float = 1.0f,
    val macMicListening: Boolean = false,
    val sharedNote: String = "",
    val sharedNoteOrigin: String = "mac",
    val sharedNoteTsMs: Long = 0L,
    val macBatteryLevel: Int = -1,
    val macBatteryCharging: Boolean = false,
    val macHasBattery: Boolean = false,
    val macPlatform: String = "",
    val macFreeBytes: Long = 0L,
    val macTotalBytes: Long = 0L,
    val permissions: ContinuityPermissionStatus = ContinuityPermissionStatus()
)

object ContinuityModels {
    private val URL_REGEX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    fun computeTextHash(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("text:".toByteArray(StandardCharsets.UTF_8))
        md.update(text.toByteArray(StandardCharsets.UTF_8))
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeImageHash(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update("image:".toByteArray(StandardCharsets.UTF_8))
        md.update(bytes)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun shouldMirrorNotification(
        pkg: String,
        ownPkg: String,
        isGroupSummary: Boolean,
        hasMediaSession: Boolean,
        mutedPackages: Set<String>,
        isOngoingBackground: Boolean = false
    ): Boolean {
        if (pkg.isBlank() || pkg == ownPkg) return false
        if (isGroupSummary || hasMediaSession || isOngoingBackground) return false
        if (pkg in mutedPackages) return false
        return true
    }

    fun extractFirstUrl(raw: String): String {
        val match = URL_REGEX.find(raw) ?: return ""
        return match.value.trimEnd('.', ',', ';', ')', ']', '}')
    }

    fun mapViewPointToRemoteNormalized(
        touchX: Float,
        touchY: Float,
        viewWidth: Float,
        viewHeight: Float,
        imageWidth: Int,
        imageHeight: Int
    ): Pair<Float, Float> {
        if (viewWidth <= 0f || viewHeight <= 0f || imageWidth <= 0 || imageHeight <= 0) {
            return 0.5f to 0.5f
        }
        val viewAspect = viewWidth / viewHeight
        val imgAspect = imageWidth.toFloat() / imageHeight.toFloat()
        val renderW: Float
        val renderH: Float
        if (imgAspect > viewAspect) {
            renderW = viewWidth
            renderH = viewWidth / imgAspect
        } else {
            renderH = viewHeight
            renderW = viewHeight * imgAspect
        }
        val offsetX = (viewWidth - renderW) / 2f
        val offsetY = (viewHeight - renderH) / 2f
        val nx = ((touchX - offsetX) / renderW).coerceIn(0f, 1f)
        val ny = ((touchY - offsetY) / renderH).coerceIn(0f, 1f)
        return nx to ny
    }
}
