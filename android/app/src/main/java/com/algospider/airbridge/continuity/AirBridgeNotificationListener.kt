package com.algospider.airbridge.continuity

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

class AirBridgeNotificationListener : NotificationListenerService() {

    private val activeSbn = ConcurrentHashMap<String, StatusBarNotification>()
    private val iconCache = ConcurrentHashMap<String, String>()
    private val recentPostFingerprints = ConcurrentHashMap<String, Pair<String, Long>>()
    private var mediaSessionManager: MediaSessionManager? = null
    private var activeMediaController: MediaController? = null
    private var sessionListener: MediaSessionManager.OnActiveSessionsChangedListener? = null

    private val mediaCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            pushCurrentMedia()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            pushCurrentMedia()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        ContinuityHub.refreshPermissions(this)
        syncSnapshot()
        attachMediaMonitor()
    }

    override fun onListenerDisconnected() {
        detachMediaMonitor()
        if (instance === this) instance = null
        activeSbn.clear()
        ContinuityHub.refreshPermissions(this)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val n = sbn.notification ?: return
        val isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val hasMedia = n.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true
        val hasReply = n.actions?.any { it.remoteInputs?.isNotEmpty() == true } == true
        val isOngoingBg = ((n.flags and Notification.FLAG_ONGOING_EVENT) != 0 && !hasReply && !sbn.isClearable) ||
            n.category == Notification.CATEGORY_PROGRESS
        if (!ContinuityModels.shouldMirrorNotification(pkg, packageName, isGroupSummary, hasMedia, emptySet(), isOngoingBg)) {
            return
        }
        val extras = n.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        val fp = "$title\u0000$text"
        val now = System.currentTimeMillis()
        val prev = recentPostFingerprints[sbn.key]
        if (prev != null && prev.first == fp && (now - prev.second) < 10_000L) {
            return
        }
        recentPostFingerprints[sbn.key] = fp to now
        activeSbn[sbn.key] = sbn
        updateActiveCount()
        ContinuityHub.sendEventToMac(this, "notification", serializeNotification(sbn))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        recentPostFingerprints.remove(sbn.key)
        if (activeSbn.remove(sbn.key) != null) {
            updateActiveCount()
            ContinuityHub.sendEventToMac(
                this,
                "notification_dismissed",
                JSONObject().put("key", sbn.key)
            )
        }
    }

    private fun updateActiveCount() {
        ContinuityHub.updateState { it.copy(activeNotificationsCount = activeSbn.size) }
    }

    private fun syncSnapshot() {
        val list = try {
            activeNotifications?.toList().orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        activeSbn.clear()
        val items = JSONArray()
        for (sbn in list) {
            val n = sbn.notification ?: continue
            val isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0
            val hasMedia = n.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true
            val hasReply = n.actions?.any { it.remoteInputs?.isNotEmpty() == true } == true
            val isOngoingBg = ((n.flags and Notification.FLAG_ONGOING_EVENT) != 0 && !hasReply && !sbn.isClearable) ||
                n.category == Notification.CATEGORY_PROGRESS
            if (!ContinuityModels.shouldMirrorNotification(sbn.packageName.orEmpty(), packageName, isGroupSummary, hasMedia, emptySet(), isOngoingBg)) {
                continue
            }
            activeSbn[sbn.key] = sbn
            items.put(serializeNotification(sbn))
        }
        updateActiveCount()
        ContinuityHub.sendEventToMac(this, "notification_snapshot", JSONObject().put("items", items))
    }

    private fun serializeNotification(sbn: StatusBarNotification): JSONObject {
        val n = sbn.notification
        val extras = n.extras ?: Bundle.EMPTY
        val pkg = sbn.packageName.orEmpty()
        val appName = try {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        } catch (_: Throwable) {
            pkg
        }

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty()

        val actionsJson = JSONArray()
        val rawActions = n.actions
        if (rawActions != null) {
            rawActions.forEachIndexed { idx, act ->
                val remoteInputs = act.remoteInputs
                val hasReply = remoteInputs != null && remoteInputs.isNotEmpty()
                val label = remoteInputs?.firstOrNull()?.label?.toString().orEmpty()
                actionsJson.put(
                    JSONObject()
                        .put("index", idx)
                        .put("title", act.title?.toString().orEmpty())
                        .put("hasRemoteInput", hasReply)
                        .put("remoteInputLabel", label)
                )
            }
        }

        return JSONObject()
            .put("key", sbn.key)
            .put("pkg", pkg)
            .put("appName", appName)
            .put("title", title)
            .put("text", text)
            .put("bigText", bigText)
            .put("subText", subText)
            .put("postTime", sbn.postTime)
            .put("clearable", sbn.isClearable)
            .put("isOngoing", (n.flags and Notification.FLAG_ONGOING_EVENT) != 0)
            .put("actions", actionsJson)
            .put("appIconBase64", getCachedAppIconBase64(pkg))
    }

    private fun getCachedAppIconBase64(pkg: String): String {
        iconCache[pkg]?.let { return it }
        return try {
            val drawable: Drawable = packageManager.getApplicationIcon(pkg)
            val size = 64
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 90, out)
            val encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            iconCache[pkg] = encoded
            encoded
        } catch (_: Throwable) {
            ""
        }
    }

    private fun attachMediaMonitor() {
        try {
            val mgr = getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
            mediaSessionManager = mgr
            val comp = ComponentName(this, AirBridgeNotificationListener::class.java)
            val listener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
                bindPrimaryMediaController(controllers?.firstOrNull())
            }
            sessionListener = listener
            mgr.addOnActiveSessionsChangedListener(listener, comp)
            bindPrimaryMediaController(mgr.getActiveSessions(comp).firstOrNull())
        } catch (_: Throwable) {
        }
    }

    private fun detachMediaMonitor() {
        try {
            activeMediaController?.unregisterCallback(mediaCallback)
            activeMediaController = null
            sessionListener?.let { mediaSessionManager?.removeOnActiveSessionsChangedListener(it) }
            sessionListener = null
        } catch (_: Throwable) {
        }
    }

    private fun bindPrimaryMediaController(controller: MediaController?) {
        if (activeMediaController?.sessionToken == controller?.sessionToken) {
            pushCurrentMedia()
            return
        }
        activeMediaController?.unregisterCallback(mediaCallback)
        activeMediaController = controller
        controller?.registerCallback(mediaCallback)
        pushCurrentMedia()
    }

    private fun pushCurrentMedia() {
        val ctrl = activeMediaController
        if (ctrl == null) {
            ContinuityHub.sendEventToMac(
                this,
                "media_state",
                JSONObject().put("isPlaying", false).put("title", "").put("artist", "")
            )
            return
        }
        val meta = ctrl.metadata
        val pb = ctrl.playbackState
        val isPlaying = pb?.state == PlaybackState.STATE_PLAYING
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
        val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val pos = pb?.position ?: 0L
        val pkg = ctrl.packageName.orEmpty()
        val appName = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Throwable) {
            pkg
        }
        var artB64 = ""
        val artBmp = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        if (artBmp != null) {
            try {
                val scaled = Bitmap.createScaledBitmap(artBmp, 160, 160, true)
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
                artB64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            } catch (_: Throwable) {
            }
        }
        ContinuityHub.sendEventToMac(
            this,
            "media_state",
            JSONObject()
                .put("isPlaying", isPlaying)
                .put("title", title)
                .put("artist", artist)
                .put("album", album)
                .put("packageName", pkg)
                .put("appName", appName)
                .put("durationMs", duration)
                .put("positionMs", pos)
                .put("artBase64", artB64)
        )
    }

    companion object {
        @Volatile
        private var instance: AirBridgeNotificationListener? = null

        fun getNotificationsJson(): JSONArray {
            val inst = instance ?: return JSONArray()
            val arr = JSONArray()
            inst.activeSbn.values.sortedByDescending { it.postTime }.forEach {
                arr.put(inst.serializeNotification(it))
            }
            return arr
        }

        fun triggerAction(key: String, actionIndex: Int, replyText: String?): Boolean {
            val inst = instance ?: return false
            val sbn = inst.activeSbn[key] ?: return false
            val actions = sbn.notification?.actions ?: return false
            if (actionIndex < 0 || actionIndex >= actions.size) return false
            val action = actions[actionIndex]
            return try {
                val remoteInputs = action.remoteInputs
                if (replyText != null && remoteInputs != null && remoteInputs.isNotEmpty()) {
                    val fillIntent = Intent()
                    val bundle = Bundle()
                    for (ri in remoteInputs) {
                        bundle.putCharSequence(ri.resultKey, replyText)
                    }
                    RemoteInput.addResultsToIntent(remoteInputs, fillIntent, bundle)
                    action.actionIntent.send(inst, 0, fillIntent)
                } else {
                    action.actionIntent.send()
                }
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun dismiss(key: String): Boolean {
            val inst = instance ?: return false
            return try {
                inst.cancelNotification(key)
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun controlMedia(context: Context, command: String): Boolean {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            when (command) {
                "vol_up" -> {
                    am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    return true
                }
                "vol_down" -> {
                    am?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    return true
                }
            }
            val ctrl = instance?.activeMediaController ?: return false
            val tc = ctrl.transportControls
            when (command) {
                "play_pause" -> {
                    val isPlaying = ctrl.playbackState?.state == PlaybackState.STATE_PLAYING
                    if (isPlaying) tc.pause() else tc.play()
                }
                "play" -> tc.play()
                "pause" -> tc.pause()
                "next" -> tc.skipToNext()
                "previous" -> tc.skipToPrevious()
                else -> return false
            }
            return true
        }
    }
}
