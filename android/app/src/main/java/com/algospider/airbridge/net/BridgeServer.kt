package com.algospider.airbridge.net

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.os.Build
import android.os.StatFs
import android.util.Base64
import androidx.core.app.NotificationCompat
import com.algospider.airbridge.AirBridgeApp
import com.algospider.airbridge.R
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.MacPeerInfo
import com.algospider.airbridge.continuity.AirBridgeControlService
import com.algospider.airbridge.continuity.AirBridgeNotificationListener
import com.algospider.airbridge.continuity.CallBridge
import com.algospider.airbridge.continuity.ContinuityCameraActivity
import com.algospider.airbridge.continuity.ContinuityHub
import com.algospider.airbridge.continuity.HandoffDispatcher
import com.algospider.airbridge.continuity.MediaConsentActivity
import com.algospider.airbridge.continuity.RingAlarmActivity
import com.algospider.airbridge.continuity.S25MediaService
import com.algospider.airbridge.continuity.S25ScreenService
import com.algospider.airbridge.continuity.SmsBridge
import com.algospider.airbridge.continuity.WirelessPairManager
import com.algospider.airbridge.saf.MacDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class BridgeServer(
    private val context: Context,
    private val port: Int,
    private val token: String
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var executor: ExecutorService? = null
    private val activeClients = AtomicInteger(0)
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()

    private data class DavLock(val token: String, val path: String, val expiresAt: Long)
    private val locks = ConcurrentHashMap<String, DavLock>()

    private val rootDir: File by lazy { BridgeConfig.getRootDir().canonicalFile }

    private val httpDateFmt = ThreadLocal.withInitial {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
    }

    private val isoDateFmt = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    fun start() {
        if (!running.compareAndSet(false, true)) return
        BridgeConfig.ensureDefaultFolders()
        executor = Executors.newFixedThreadPool(16)
        val ss = ServerSocket(port, 64, InetAddress.getByName("0.0.0.0"))
        ss.reuseAddress = true
        serverSocket = ss
        Thread({
            while (running.get()) {
                try {
                    val client = ss.accept()
                    executor?.execute { handleClient(client) }
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "AirBridge-Accept").start()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            serverSocket?.close()
        } catch (_: Throwable) {
        }
        serverSocket = null
        for (sock in activeSockets.toList()) {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
        }
        activeSockets.clear()
        executor?.shutdownNow()
        executor = null
    }

    private fun handleClient(socket: Socket) {
        activeSockets.add(socket)
        val count = activeClients.incrementAndGet()
        AirBridgeApp.updateState { it.copy(activeClients = count) }
        try {
            socket.soTimeout = 45_000
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)

            while (running.get()) {
                val reqLine = readLineCrlf(input) ?: break
                if (reqLine.isEmpty()) continue
                val parts = reqLine.split(" ")
                if (parts.size < 2) break
                val method = parts[0].uppercase(Locale.US)
                val rawTarget = parts[1]

                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLineCrlf(input) ?: return
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                            line.substring(idx + 1).trim()
                    }
                }

                if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
                    output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                    output.flush()
                }

                val qIdx = rawTarget.indexOf('?')
                val rawPath = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
                val rawQuery = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
                val queryParams = parseQuery(rawQuery)

                val isHealth = method == "GET" && rawPath == "/health"
                val isPublicPair = rawPath == "/api/v1/pair/request" || rawPath == "/api/v1/pair/status"
                val authorized = isHealth || isPublicPair || isAuthorized(headers)

                val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
                val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L

                if (!authorized) {
                    drainBody(input, isChunked, contentLength)
                    sendText(output, 401, "Unauthorized", "Unauthorized\n", extraHeaders = mapOf("WWW-Authenticate" to "Bearer realm=\"AirBridge\""))
                    if (headers["connection"]?.equals("close", ignoreCase = true) == true) break
                    continue
                }

                val closeRequested = headers["connection"]?.equals("close", ignoreCase = true) == true
                val keepAlive = !closeRequested

                when {
                    isHealth -> {
                        drainBody(input, isChunked, contentLength)
                        val json = JSONObject()
                            .put("ok", true)
                            .put("app", "AirBridge")
                            .put("model", Build.MODEL)
                            .put("manufacturer", Build.MANUFACTURER)
                            .put("android", Build.VERSION.RELEASE)
                            .put("sdk", Build.VERSION.SDK_INT)
                            .toString()
                        sendJson(output, 200, json, keepAlive)
                    }

                    rawPath.startsWith("/api/v1/") -> {
                        handleApi(method, rawPath, queryParams, headers, input, output, isChunked, contentLength, keepAlive)
                    }

                    else -> {
                        val davPath = if (rawPath.startsWith("/dav")) {
                            val stripped = rawPath.removePrefix("/dav")
                            if (stripped.isEmpty()) "/" else stripped
                        } else {
                            rawPath
                        }
                        handleWebDav(method, davPath, headers, input, output, isChunked, contentLength, keepAlive)
                    }
                }

                if (!keepAlive) break
            }
        } catch (_: Throwable) {
        } finally {
            activeSockets.remove(socket)
            try {
                socket.close()
            } catch (_: Throwable) {
            }
            val rem = activeClients.decrementAndGet().coerceAtLeast(0)
            AirBridgeApp.updateState { it.copy(activeClients = rem) }
        }
    }

    private fun constantTimeEquals(a: String?, b: String): Boolean {
        if (a == null) return false
        return MessageDigest.isEqual(a.toByteArray(StandardCharsets.UTF_8), b.toByteArray(StandardCharsets.UTF_8))
    }

    private fun isAuthorized(headers: Map<String, String>): Boolean {
        if (constantTimeEquals(headers["x-airbridge-token"], token)) return true
        val auth = headers["authorization"] ?: return false
        if (auth.startsWith("Bearer ", ignoreCase = true)) {
            return constantTimeEquals(auth.substring(7).trim(), token)
        }
        if (auth.startsWith("Basic ", ignoreCase = true)) {
            val decoded = try {
                String(android.util.Base64.decode(auth.substring(6).trim(), android.util.Base64.DEFAULT), StandardCharsets.UTF_8)
            } catch (_: Throwable) {
                return false
            }
            val pass = decoded.substringAfter(':', "")
            return constantTimeEquals(pass, token)
        }
        return false
    }

    // ==================== REST SYNC API ====================

    private fun handleApi(
        method: String,
        path: String,
        query: Map<String, String>,
        headers: Map<String, String>,
        input: InputStream,
        output: OutputStream,
        isChunked: Boolean,
        contentLength: Long,
        keepAlive: Boolean
    ) {
        when (path) {
            "/api/v1/info" -> {
                drainBody(input, isChunked, contentLength)
                val stats = BridgeConfig.collectStorageStats()
                val (batLevel, charging) = BridgeConfig.getBatteryInfo(context)
                val json = JSONObject()
                    .put("model", Build.MODEL)
                    .put("manufacturer", Build.MANUFACTURER)
                    .put("android", Build.VERSION.RELEASE)
                    .put("sdk", Build.VERSION.SDK_INT)
                    .put("ip", BridgeConfig.getWifiIpAddress(context))
                    .put("port", port)
                    .put("batteryLevel", batLevel)
                    .put("batteryCharging", charging)
                    .put("hasAllFilesAccess", BridgeConfig.hasStoragePermission())
                    .put("totalBytes", stats.totalBytes)
                    .put("freeBytes", stats.freeBytes)
                    .put("usedBytes", stats.usedBytes)
                    .put("folders", JSONObject()
                        .put("DCIM", stats.dcimBytes)
                        .put("Download", stats.downloadBytes)
                        .put("Documents", stats.documentsBytes)
                        .put("Pictures", stats.picturesBytes)
                    )
                    .put("clutterCount", stats.clutterFiles.size)
                    .put("clutterBytes", stats.clutterFiles.sumOf { it.second })
                sendJson(output, 200, json.toString(), keepAlive)
            }

            "/api/v1/manifest" -> {
                drainBody(input, isChunked, contentLength)
                val rel = query["path"].orEmpty()
                val includeHash = query["hash"] == "1"
                val respectNomedia = query["nomedia"] != "0" && BridgeConfig.isSkipNomedia(context)
                val target = resolveSafeFile(rel)
                if (target == null) {
                    sendJson(output, 403, JSONObject().put("error", "Invalid path").toString(), keepAlive)
                    return
                }
                if (!target.exists()) {
                    sendJson(output, 200, JSONObject().put("root", rel).put("exists", false).put("entries", JSONArray()).toString(), keepAlive)
                    return
                }
                val entries = JSONArray()
                val basePrefix = target.canonicalPath
                val stack = ArrayDeque<File>()
                if (target.isDirectory) stack.add(target)
                var totalFiles = 0
                var totalBytes = 0L
                var skippedNomedia = 0
                while (stack.isNotEmpty()) {
                    val dir = stack.removeLast()
                    val dirCanon = dir.canonicalPath
                    if (respectNomedia && dirCanon != basePrefix && File(dir, ".nomedia").exists()) {
                        skippedNomedia++
                        continue
                    }
                    val children = dir.listFiles() ?: continue
                    for (child in children) {
                        val name = child.name
                        if (shouldIgnoreSyncEntry(name)) continue
                        val childRel = child.canonicalPath.removePrefix(basePrefix).trimStart('/')
                        if (rel.isEmpty() && (childRel == "Android" || childRel.startsWith("Android/"))) continue
                        if (child.isDirectory) {
                            if (respectNomedia && File(child, ".nomedia").exists()) {
                                skippedNomedia++
                                continue
                            }
                            entries.put(
                                JSONObject()
                                    .put("path", childRel)
                                    .put("isDir", true)
                                    .put("size", 0L)
                                    .put("mtimeMs", child.lastModified())
                            )
                            stack.add(child)
                        } else if (child.isFile) {
                            val sz = child.length()
                            totalFiles++
                            totalBytes += sz
                            val item = JSONObject()
                                .put("path", childRel)
                                .put("isDir", false)
                                .put("size", sz)
                                .put("mtimeMs", child.lastModified())
                            if (includeHash && sz <= 64 * 1024 * 1024L) {
                                item.put("sha256", sha256File(child))
                            }
                            entries.put(item)
                        }
                    }
                }
                val resp = JSONObject()
                    .put("root", rel)
                    .put("exists", true)
                    .put("totalFiles", totalFiles)
                    .put("totalBytes", totalBytes)
                    .put("skippedNomedia", skippedNomedia)
                    .put("entries", entries)
                sendJson(output, 200, resp.toString(), keepAlive)
            }

            "/api/v1/file" -> {
                val rel = query["path"].orEmpty()
                val target = resolveSafeFile(rel)
                if (target == null) {
                    drainBody(input, isChunked, contentLength)
                    sendJson(output, 403, JSONObject().put("error", "Invalid path").toString(), keepAlive)
                    return
                }
                when (method) {
                    "GET", "HEAD" -> {
                        drainBody(input, isChunked, contentLength)
                        if (!target.exists() || !target.isFile) {
                            sendText(output, 404, "Not Found", "Not Found\n", keepAlive)
                            return
                        }
                        serveFileBytes(target, rel, method == "HEAD", headers["range"], output, keepAlive, "DOWN")
                    }
                    "PUT" -> {
                        val parent = target.parentFile
                        if (parent != null && !parent.exists()) parent.mkdirs()
                        val wrote = writeRequestBodyToFile(input, target, isChunked, contentLength)
                        val mtime = query["mtime"]?.toLongOrNull()
                        if (mtime != null && mtime > 0L) {
                            target.setLastModified(mtime)
                        }
                        scanMedia(target)
                        BridgeConfig.invalidateStorageCache()
                        AirBridgeApp.recordTransfer(rel, "UP", wrote)
                        sendJson(
                            output,
                            200,
                            JSONObject()
                                .put("ok", true)
                                .put("path", rel)
                                .put("bytes", wrote)
                                .put("mtimeMs", target.lastModified())
                                .toString(),
                            keepAlive
                        )
                    }
                    "DELETE" -> {
                        drainBody(input, isChunked, contentLength)
                        if (target.canonicalPath == rootDir.canonicalPath) {
                            sendJson(output, 403, JSONObject().put("error", "Cannot delete storage root").toString(), keepAlive)
                            return
                        }
                        val hadFile = target.exists()
                        val ok = if (hadFile) target.deleteRecursively() else true
                        if (ok) {
                            if (hadFile) scanMediaPath(target.absolutePath)
                            BridgeConfig.invalidateStorageCache()
                            AirBridgeApp.recordTransfer(rel, "DEL", 0L)
                        }
                        sendJson(output, if (ok) 200 else 500, JSONObject().put("ok", ok).toString(), keepAlive)
                    }
                    else -> {
                        drainBody(input, isChunked, contentLength)
                        sendText(output, 405, "Method Not Allowed", "Method Not Allowed\n", keepAlive)
                    }
                }
            }

            "/api/v1/mkdir" -> {
                drainBody(input, isChunked, contentLength)
                val rel = query["path"].orEmpty()
                val target = resolveSafeFile(rel)
                if (target == null) {
                    sendJson(output, 403, JSONObject().put("error", "Invalid path").toString(), keepAlive)
                    return
                }
                val ok = target.exists() || target.mkdirs()
                sendJson(output, if (ok) 200 else 500, JSONObject().put("ok", ok).toString(), keepAlive)
            }

            "/api/v1/clutter" -> {
                drainBody(input, isChunked, contentLength)
                val stats = BridgeConfig.collectStorageStats()
                val arr = JSONArray()
                for ((name, sz) in stats.clutterFiles) {
                    arr.put(JSONObject().put("name", name).put("size", sz))
                }
                sendJson(output, 200, JSONObject().put("files", arr).put("count", stats.clutterFiles.size).toString(), keepAlive)
            }

            "/api/v1/ls" -> {
                drainBody(input, isChunked, contentLength)
                val rel = query["path"].orEmpty().trim('/')
                val sortBy = query["sort"].orEmpty().lowercase(Locale.US)
                val target = resolveSafeFile(rel)
                if (target == null || !target.exists() || !target.isDirectory) {
                    sendJson(output, 404, JSONObject().put("error", "Directory not found").toString(), keepAlive)
                    return
                }
                val arr = JSONArray()
                val basePath = rootDir.canonicalPath
                val rawChildren = target.listFiles()?.toList() ?: emptyList()
                val children = when (sortBy) {
                    "mtime" -> rawChildren.sortedWith(compareBy<File>({ !it.isDirectory }, { -it.lastModified() }, { it.name.lowercase(Locale.US) }))
                    "size" -> rawChildren.sortedWith(compareBy<File>({ !it.isDirectory }, { if (it.isDirectory) 0L else -it.length() }, { it.name.lowercase(Locale.US) }))
                    else -> rawChildren.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.startsWith(".") }, { it.name.lowercase(Locale.US) }))
                }
                for (child in children) {
                    if (shouldIgnoreSyncEntry(child.name)) continue
                    val relChild = child.canonicalPath.removePrefix(basePath).trimStart('/')
                    arr.put(
                        JSONObject()
                            .put("name", child.name)
                            .put("path", relChild)
                            .put("isDir", child.isDirectory)
                            .put("size", if (child.isDirectory) 0L else child.length())
                            .put("mtimeMs", child.lastModified())
                    )
                }
                sendJson(output, 200, JSONObject().put("path", rel).put("entries", arr).toString(), keepAlive)
            }

            "/api/v1/mac-peer" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                try {
                    val obj = JSONObject(String(body, StandardCharsets.UTF_8))
                    val peer = MacPeerInfo(
                        host = obj.optString("macHost", ""),
                        port = obj.optInt("macPort", 8788),
                        mediaPort = obj.optInt("mediaPort", 8789),
                        name = obj.optString("macName", "Mac"),
                        shareRoot = obj.optString("macRoot", "")
                    )
                    if (peer.host.isNotBlank()) {
                        BridgeConfig.saveMacPeer(context, peer)
                        AirBridgeApp.updateState { it.copy(macPeer = peer) }
                        MacDocumentsProvider.notifyRootsChanged(context)
                        ContinuityHub.pullMacClipboardAndTelemetry(context)
                    }
                    sendJson(output, 200, JSONObject().put("ok", true).toString(), keepAlive)
                } catch (_: Throwable) {
                    sendJson(output, 400, JSONObject().put("error", "Invalid JSON").toString(), keepAlive)
                }
            }

            "/api/v1/pair/request" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                val obj = try {
                    JSONObject(String(body, StandardCharsets.UTF_8))
                } catch (_: Throwable) {
                    JSONObject()
                }
                val (session, err) = WirelessPairManager.createRequest(
                    context,
                    obj.optString("macName", "Mac"),
                    obj.optString("code", "")
                )
                if (session == null) {
                    sendJson(output, 429, JSONObject().put("ok", false).put("error", err ?: "Rate limited").toString(), keepAlive)
                } else {
                    sendJson(
                        output,
                        200,
                        JSONObject()
                            .put("ok", true)
                            .put("requestId", session.id)
                            .put("code", session.code)
                            .put("model", Build.MODEL)
                            .toString(),
                        keepAlive
                    )
                }
            }

            "/api/v1/pair/status" -> {
                drainBody(input, isChunked, contentLength)
                val reqId = query["id"].orEmpty()
                val (status, pairedToken, err) = WirelessPairManager.pollStatus(context, reqId)
                val out = JSONObject()
                    .put("ok", status == "approved" || status == "pending")
                    .put("status", status)
                    .put("approved", status == "approved")
                if (pairedToken != null) {
                    out.put("token", pairedToken)
                    out.put("model", Build.MODEL)
                    out.put("ip", BridgeConfig.getWifiIpAddress(context))
                    out.put("port", port)
                }
                if (err != null) out.put("error", err)
                sendJson(output, 200, out.toString(), keepAlive)
            }

            "/api/v1/continuity/status" -> {
                drainBody(input, isChunked, contentLength)
                ContinuityHub.refreshPermissions(context)
                val s = ContinuityHub.state.value
                val p = s.permissions
                val nm = context.getSystemService(NotificationManager::class.java)
                val dndOn = nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
                val resp = JSONObject()
                    .put("ok", true)
                    .put("dndEnabled", dndOn)
                    .put("activeNotifications", s.activeNotificationsCount)
                    .put("ringing", s.ringingActive)
                    .put("mediaBridgeState", JSONObject()
                        .put("s25CameraStreaming", s.s25CameraStreaming)
                        .put("s25MicStreaming", s.s25MicStreaming)
                        .put("s25ScreenStreaming", s.s25ScreenStreaming)
                        .put("facing", s.s25CameraFacing)
                        .put("torch", s.s25Torch)
                        .put("zoom", s.s25Zoom.toDouble())
                    )
                    .put("permissions", JSONObject()
                        .put("notificationAccess", p.notificationAccess)
                        .put("smsAccess", p.smsAccess)
                        .put("contactsAccess", p.contactsAccess)
                        .put("phoneAndCallsAccess", p.phoneAndCallsAccess)
                        .put("cameraAccess", p.cameraAccess)
                        .put("micAccess", p.micAccess)
                        .put("accessibilityControl", p.accessibilityControl)
                        .put("dndPolicyAccess", p.dndPolicyAccess)
                        .put("clipboardImeEnabled", p.clipboardImeEnabled)
                    )
                sendJson(output, 200, resp.toString(), keepAlive)
            }

            "/api/v1/continuity/clipboard" -> {
                if (method == "GET") {
                    drainBody(input, isChunked, contentLength)
                    val cur = ContinuityHub.state.value.latestClipboard
                    val obj = JSONObject().put("ok", true)
                    if (cur != null) {
                        obj.put(
                            "clipboard",
                            JSONObject()
                                .put("origin", cur.origin)
                                .put("kind", cur.kind)
                                .put("text", cur.text)
                                .put("imageBase64", cur.imageBase64)
                                .put("mime", cur.mime)
                                .put("hash", cur.hash)
                                .put("tsMs", cur.tsMs)
                        )
                    }
                    sendJson(output, 200, obj.toString(), keepAlive)
                } else {
                    val body = readBodyBytes(input, isChunked, contentLength)
                    try {
                        val obj = JSONObject(String(body, StandardCharsets.UTF_8))
                        val applied = ContinuityHub.applyClipboardFromMac(context, obj)
                        sendJson(output, 200, JSONObject().put("ok", true).put("hash", applied.hash).toString(), keepAlive)
                    } catch (t: Throwable) {
                        sendJson(output, 400, JSONObject().put("ok", false).put("error", t.message ?: "Bad clipboard payload").toString(), keepAlive)
                    }
                }
            }

            "/api/v1/continuity/notifications" -> {
                drainBody(input, isChunked, contentLength)
                sendJson(
                    output,
                    200,
                    JSONObject().put("ok", true).put("notifications", AirBridgeNotificationListener.getNotificationsJson()).toString(),
                    keepAlive
                )
            }

            "/api/v1/continuity/notifications/action" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                try {
                    val obj = JSONObject(String(body, StandardCharsets.UTF_8))
                    val key = obj.getString("key")
                    val idx = obj.optInt("actionIndex", 0)
                    val reply = if (obj.has("replyText") && !obj.isNull("replyText")) obj.getString("replyText") else null
                    val ok = AirBridgeNotificationListener.triggerAction(key, idx, reply)
                    sendJson(output, if (ok) 200 else 404, JSONObject().put("ok", ok).toString(), keepAlive)
                } catch (t: Throwable) {
                    sendJson(output, 400, JSONObject().put("ok", false).put("error", t.message ?: "Action error").toString(), keepAlive)
                }
            }

            "/api/v1/continuity/notifications/dismiss" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                try {
                    val obj = JSONObject(String(body, StandardCharsets.UTF_8))
                    val ok = AirBridgeNotificationListener.dismiss(obj.getString("key"))
                    sendJson(output, 200, JSONObject().put("ok", ok).toString(), keepAlive)
                } catch (t: Throwable) {
                    sendJson(output, 400, JSONObject().put("ok", false).put("error", t.message ?: "Dismiss error").toString(), keepAlive)
                }
            }

            "/api/v1/continuity/sms/threads" -> {
                drainBody(input, isChunked, contentLength)
                val limit = query["limit"]?.toIntOrNull() ?: 40
                sendJson(output, 200, SmsBridge.listThreads(context, limit).toString(), keepAlive)
            }

            "/api/v1/continuity/sms/messages" -> {
                drainBody(input, isChunked, contentLength)
                val tid = query["threadId"]?.toLongOrNull() ?: 0L
                val limit = query["limit"]?.toIntOrNull() ?: 80
                sendJson(output, 200, SmsBridge.getMessages(context, tid, limit).toString(), keepAlive)
            }

            "/api/v1/continuity/sms/send" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                try {
                    val obj = JSONObject(String(body, StandardCharsets.UTF_8))
                    val res = SmsBridge.sendSms(context, obj.getString("address"), obj.getString("body"))
                    sendJson(output, if (res.optBoolean("ok")) 200 else 400, res.toString(), keepAlive)
                } catch (t: Throwable) {
                    sendJson(output, 400, JSONObject().put("ok", false).put("error", t.message ?: "SMS send error").toString(), keepAlive)
                }
            }

            "/api/v1/continuity/contacts" -> {
                drainBody(input, isChunked, contentLength)
                val q = query["q"].orEmpty()
                val limit = query["limit"]?.toIntOrNull() ?: 40
                sendJson(output, 200, SmsBridge.searchContacts(context, q, limit).toString(), keepAlive)
            }

            "/api/v1/continuity/calls/log" -> {
                drainBody(input, isChunked, contentLength)
                val limit = query["limit"]?.toIntOrNull() ?: 40
                sendJson(output, 200, CallBridge.getCallLog(context, limit).toString(), keepAlive)
            }

            "/api/v1/continuity/calls/action" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                try {
                    val obj = JSONObject(String(body, StandardCharsets.UTF_8))
                    val res = CallBridge.performAction(
                        context,
                        obj.getString("action"),
                        obj.optString("number", ""),
                        obj.optString("message", "")
                    )
                    sendJson(output, if (res.optBoolean("ok")) 200 else 400, res.toString(), keepAlive)
                } catch (t: Throwable) {
                    sendJson(output, 400, JSONObject().put("ok", false).put("error", t.message ?: "Call error").toString(), keepAlive)
                }
            }

            "/api/v1/continuity/media/control" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                try {
                    val obj = JSONObject(String(body, StandardCharsets.UTF_8))
                    val ok = AirBridgeNotificationListener.controlMedia(context, obj.getString("command"))
                    sendJson(output, 200, JSONObject().put("ok", ok).toString(), keepAlive)
                } catch (t: Throwable) {
                    sendJson(output, 400, JSONObject().put("ok", false).put("error", t.message ?: "Media error").toString(), keepAlive)
                }
            }

            "/api/v1/continuity/ring" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                val active = try {
                    JSONObject(String(body, StandardCharsets.UTF_8)).optBoolean("active", true)
                } catch (_: Throwable) {
                    true
                }
                if (active) RingAlarmActivity.startRing(context) else RingAlarmActivity.stopRing(context)
                sendJson(output, 200, JSONObject().put("ok", true).put("active", active).toString(), keepAlive)
            }

            "/api/v1/continuity/handoff" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                try {
                    val obj = JSONObject(String(body, StandardCharsets.UTF_8))
                    HandoffDispatcher.deliverFromMac(
                        context,
                        obj.optString("url", ""),
                        obj.optString("text", ""),
                        obj.optString("title", "")
                    )
                    sendJson(output, 200, JSONObject().put("ok", true).toString(), keepAlive)
                } catch (t: Throwable) {
                    sendJson(output, 400, JSONObject().put("ok", false).put("error", t.message ?: "Handoff error").toString(), keepAlive)
                }
            }

            "/api/v1/continuity/camera/capture" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                val mode = try {
                    JSONObject(String(body, StandardCharsets.UTF_8)).optString("mode", "photo")
                } catch (_: Throwable) {
                    "photo"
                }
                val reqId = UUID.randomUUID().toString()
                val i = Intent(context, ContinuityCameraActivity::class.java)
                    .putExtra("mode", mode)
                    .putExtra("requestId", reqId)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
                sendJson(output, 200, JSONObject().put("ok", true).put("requestId", reqId).put("mode", mode).toString(), keepAlive)
            }

            "/api/v1/continuity/dnd" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                val enabled = try {
                    JSONObject(String(body, StandardCharsets.UTF_8)).optBoolean("enabled", true)
                } catch (_: Throwable) {
                    true
                }
                val nm = context.getSystemService(NotificationManager::class.java)
                if (nm == null || !nm.isNotificationPolicyAccessGranted) {
                    sendJson(
                        output,
                        403,
                        JSONObject().put("ok", false).put("permissionRequired", "ACCESS_NOTIFICATION_POLICY").put("error", "Grant Do Not Disturb access on Galaxy S25").toString(),
                        keepAlive
                    )
                } else {
                    nm.setInterruptionFilter(
                        if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
                    )
                    ContinuityHub.pushPhoneTelemetry(context)
                    sendJson(output, 200, JSONObject().put("ok", true).put("dndEnabled", enabled).toString(), keepAlive)
                }
            }

            "/api/v1/continuity/media-bridge" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                val obj = try {
                    JSONObject(String(body, StandardCharsets.UTF_8))
                } catch (_: Throwable) {
                    JSONObject()
                }
                val wantCam = obj.optBoolean("camera", false)
                val wantMic = obj.optBoolean("mic", false)
                val facing = obj.optString("facing", "back")
                val torch = obj.optBoolean("torch", false)
                val zoom = obj.optDouble("zoom", 1.0).toFloat()
                val started = S25MediaService.updateStreams(context, wantCam, wantMic, facing, torch, zoom)
                if (!started && (wantCam || wantMic)) {
                    val prompt = Intent(context, MediaConsentActivity::class.java)
                        .putExtra(S25MediaService.EXTRA_CAMERA, wantCam)
                        .putExtra(S25MediaService.EXTRA_MIC, wantMic)
                        .putExtra(S25MediaService.EXTRA_FACING, facing)
                        .putExtra(S25MediaService.EXTRA_TORCH, torch)
                        .putExtra(S25MediaService.EXTRA_ZOOM, zoom)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        val pi = PendingIntent.getActivity(
                            context,
                            79,
                            prompt,
                            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                        )
                        val notif = NotificationCompat.Builder(context, AirBridgeApp.CHANNEL_ID)
                            .setSmallIcon(R.drawable.ic_bridge_tile)
                            .setContentTitle("Allow Mac Camera / Mic Stream")
                            .setContentText("Tap to start live Galaxy S25 stream")
                            .setAutoCancel(true)
                            .setPriority(NotificationCompat.PRIORITY_HIGH)
                            .setContentIntent(pi)
                            .build()
                        context.getSystemService(NotificationManager::class.java)?.notify(8791, notif)
                    } catch (_: Throwable) {
                    }
                    try {
                        context.startActivity(prompt)
                    } catch (_: Throwable) {
                    }
                    sendJson(output, 202, JSONObject().put("ok", false).put("needsApproval", true).put("error", "Tap notification on Galaxy S25 to allow stream").toString(), keepAlive)
                } else {
                    sendJson(output, 200, JSONObject().put("ok", true).put("camera", wantCam).put("mic", wantMic).put("facing", facing).put("zoom", zoom.toDouble()).toString(), keepAlive)
                }
            }

            "/api/v1/continuity/photos/recent" -> {
                drainBody(input, isChunked, contentLength)
                val limit = (query["limit"]?.toIntOrNull() ?: 30).coerceIn(1, 60)
                val arr = collectRecentPhotoThumbnails(limit)
                sendJson(output, 200, JSONObject().put("ok", true).put("photos", arr).toString(), keepAlive)
            }

            "/api/v1/continuity/note" -> {
                if (method == "GET") {
                    drainBody(input, isChunked, contentLength)
                    val cur = ContinuityHub.state.value
                    sendJson(
                        output,
                        200,
                        JSONObject().put("ok", true).put(
                            "note",
                            JSONObject()
                                .put("origin", cur.sharedNoteOrigin)
                                .put("text", cur.sharedNote)
                                .put("tsMs", cur.sharedNoteTsMs)
                        ).toString(),
                        keepAlive
                    )
                } else {
                    val body = readBodyBytes(input, isChunked, contentLength)
                    val obj = try {
                        JSONObject(String(body, StandardCharsets.UTF_8))
                    } catch (_: Throwable) {
                        JSONObject()
                    }
                    ContinuityHub.updateSharedNote(
                        context,
                        obj.optString("origin", "mac"),
                        obj.optString("text", ""),
                        obj.optLong("tsMs", System.currentTimeMillis()),
                        pushToMac = false
                    )
                    sendJson(output, 200, JSONObject().put("ok", true).toString(), keepAlive)
                }
            }

            "/api/v1/continuity/camera/frame" -> {
                drainBody(input, isChunked, contentLength)
                val jpeg = S25MediaService.latestFrame
                if (jpeg == null) {
                    sendJson(output, 503, JSONObject().put("error", "S25 camera stream not active").toString(), keepAlive)
                } else {
                    sendBytes(output, 200, "OK", jpeg, "image/jpeg", keepAlive)
                }
            }

            "/api/v1/continuity/camera/stream" -> {
                drainBody(input, isChunked, contentLength)
                val hdr = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=airbridgeframe\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
                output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                output.flush()
                var lastSeq = -1L
                try {
                    while (running.get()) {
                        val (seq, frame) = S25MediaService.waitNextFrame(lastSeq, 800L)
                        if (frame != null && seq != lastSeq) {
                            lastSeq = seq
                            val partHdr = "--airbridgeframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n"
                            output.write(partHdr.toByteArray(StandardCharsets.US_ASCII))
                            output.write(frame)
                            output.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
                            output.flush()
                        } else if (!ContinuityHub.state.value.s25CameraStreaming && frame == null) {
                            Thread.sleep(200)
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            "/api/v1/continuity/screen/start" -> {
                drainBody(input, isChunked, contentLength)
                if (ContinuityHub.state.value.s25ScreenStreaming) {
                    sendJson(output, 200, JSONObject().put("ok", true).put("streaming", true).toString(), keepAlive)
                } else {
                    val prompted = S25ScreenService.promptStart(context)
                    sendJson(
                        output,
                        202,
                        JSONObject()
                            .put("ok", prompted)
                            .put("needsApproval", true)
                            .put("error", "Tap 'Start now' / Allow on your Galaxy S25 screen to mirror wirelessly (no USB)")
                            .toString(),
                        keepAlive
                    )
                }
            }

            "/api/v1/continuity/screen/stop" -> {
                drainBody(input, isChunked, contentLength)
                S25ScreenService.stop(context)
                sendJson(output, 200, JSONObject().put("ok", true).put("streaming", false).toString(), keepAlive)
            }

            "/api/v1/continuity/screen/frame" -> {
                drainBody(input, isChunked, contentLength)
                val jpeg = S25ScreenService.latestFrame
                if (jpeg == null) {
                    sendJson(output, 503, JSONObject().put("error", "S25 screen stream not active").toString(), keepAlive)
                } else {
                    sendBytes(output, 200, "OK", jpeg, "image/jpeg", keepAlive)
                }
            }

            "/api/v1/continuity/screen/stream" -> {
                drainBody(input, isChunked, contentLength)
                val hdr = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=airbridgeframe\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
                output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                output.flush()
                var lastSeq = -1L
                try {
                    while (running.get()) {
                        val (seq, frame) = S25ScreenService.waitNextFrame(lastSeq, 800L)
                        if (frame != null && seq != lastSeq) {
                            lastSeq = seq
                            val partHdr = "--airbridgeframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n"
                            output.write(partHdr.toByteArray(StandardCharsets.US_ASCII))
                            output.write(frame)
                            output.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
                            output.flush()
                        } else if (!ContinuityHub.state.value.s25ScreenStreaming && frame == null) {
                            Thread.sleep(200)
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            "/api/v1/continuity/screen/input" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                val obj = try {
                    JSONObject(String(body, StandardCharsets.UTF_8))
                } catch (_: Throwable) {
                    JSONObject()
                }
                val (ok, detail) = AirBridgeControlService.performRemoteInput(
                    action = obj.optString("action", "tap"),
                    x = obj.optDouble("x", 0.5).toFloat(),
                    y = obj.optDouble("y", 0.5).toFloat(),
                    x2 = obj.optDouble("x2", 0.5).toFloat(),
                    y2 = obj.optDouble("y2", 0.5).toFloat(),
                    dx = obj.optDouble("dx", 0.0).toFloat(),
                    dy = obj.optDouble("dy", 0.0).toFloat(),
                    text = obj.optString("text", "")
                )
                if (!ok && detail == "ACCESSIBILITY_REQUIRED") {
                    sendJson(
                        output,
                        403,
                        JSONObject()
                            .put("ok", false)
                            .put("permissionRequired", "ACCESSIBILITY_SERVICE")
                            .put("error", "Enable AirBridge Touch Control in S25 Settings -> Accessibility -> Installed apps (no USB needed)")
                            .toString(),
                        keepAlive
                    )
                } else {
                    sendJson(output, if (ok) 200 else 400, JSONObject().put("ok", ok).put("detail", detail).toString(), keepAlive)
                }
            }

            "/api/v1/continuity/mic/stream" -> {
                drainBody(input, isChunked, contentLength)
                val hdr = "HTTP/1.1 200 OK\r\nContent-Type: audio/L16; rate=48000; channels=1\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
                output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
                output.flush()
                val q = S25MediaService.subscribeMic()
                try {
                    while (running.get()) {
                        val chunk = S25MediaService.pollMicChunk(q)
                        if (chunk != null) {
                            output.write(chunk)
                            output.flush()
                        } else if (!ContinuityHub.state.value.s25MicStreaming) {
                            Thread.sleep(150)
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    S25MediaService.unsubscribeMic(q)
                }
            }

            "/api/v1/cleanup" -> {
                val body = readBodyBytes(input, isChunked, contentLength)
                val mode = try {
                    JSONObject(String(body, StandardCharsets.UTF_8)).optString("mode", "archive")
                } catch (_: Throwable) {
                    "archive"
                }
                val result = cleanupRootXmlClutter(permanent = mode == "delete")
                sendJson(output, 200, JSONObject().put("ok", true).put("moved", result.first).put("bytes", result.second).toString(), keepAlive)
            }

            else -> {
                drainBody(input, isChunked, contentLength)
                sendJson(output, 404, JSONObject().put("error", "Unknown endpoint").toString(), keepAlive)
            }
        }
    }

    fun cleanupRootXmlClutter(permanent: Boolean = false): Pair<Int, Long> {
        val trashDir = File(rootDir, "AirBridgeTrash/root-xml-dumps")
        if (!permanent && !trashDir.exists()) trashDir.mkdirs()
        var count = 0
        var bytes = 0L
        rootDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".xml", ignoreCase = true)) {
                val len = f.length()
                val ok = if (permanent) {
                    f.delete()
                } else {
                    f.renameTo(File(trashDir, f.name))
                }
                if (ok) {
                    count++
                    bytes += len
                }
            }
        }
        if (count > 0) {
            BridgeConfig.invalidateStorageCache()
            AirBridgeApp.recordTransfer("Root XML clutter ($count files)", "DEL", bytes)
        }
        return count to bytes
    }

    // ==================== WEBDAV CLASS 2 ====================

    private fun handleWebDav(
        method: String,
        davPath: String,
        headers: Map<String, String>,
        input: InputStream,
        output: OutputStream,
        isChunked: Boolean,
        contentLength: Long,
        keepAlive: Boolean
    ) {
        val decodedRel = urlDecodePath(davPath).trimStart('/')
        val target = resolveSafeFile(decodedRel)
        if (target == null) {
            drainBody(input, isChunked, contentLength)
            sendText(output, 403, "Forbidden", "Forbidden\n", keepAlive)
            return
        }

        when (method) {
            "OPTIONS" -> {
                drainBody(input, isChunked, contentLength)
                val hdrs = mapOf(
                    "DAV" to "1, 2",
                    "MS-Author-Via" to "DAV",
                    "Allow" to "OPTIONS, GET, HEAD, PUT, DELETE, PROPFIND, PROPPATCH, MKCOL, MOVE, COPY, LOCK, UNLOCK"
                )
                sendBytes(output, 200, "OK", ByteArray(0), "text/plain", keepAlive, hdrs)
            }

            "PROPFIND" -> {
                drainBody(input, isChunked, contentLength)
                if (!target.exists()) {
                    sendText(output, 404, "Not Found", "Not Found\n", keepAlive)
                    return
                }
                val depth = headers["depth"]?.trim() ?: "1"
                val xml = buildPropfindXml(davPath, target, depth)
                sendBytes(
                    output,
                    207,
                    "Multi-Status",
                    xml.toByteArray(StandardCharsets.UTF_8),
                    "application/xml; charset=utf-8",
                    keepAlive
                )
            }

            "PROPPATCH" -> {
                drainBody(input, isChunked, contentLength)
                if (!target.exists()) {
                    sendText(output, 404, "Not Found", "Not Found\n", keepAlive)
                    return
                }
                val href = normalizeHref(davPath, target.isDirectory)
                val xml = """<?xml version="1.0" encoding="utf-8"?>
<D:multistatus xmlns:D="DAV:">
  <D:response>
    <D:href>$href</D:href>
    <D:propstat>
      <D:prop/>
      <D:status>HTTP/1.1 200 OK</D:status>
    </D:propstat>
  </D:response>
</D:multistatus>"""
                sendBytes(output, 207, "Multi-Status", xml.toByteArray(StandardCharsets.UTF_8), "application/xml; charset=utf-8", keepAlive)
            }

            "GET", "HEAD" -> {
                drainBody(input, isChunked, contentLength)
                if (!target.exists()) {
                    sendText(output, 404, "Not Found", "Not Found\n", keepAlive)
                    return
                }
                if (target.isDirectory) {
                    val listing = buildHtmlDirectoryListing(davPath, target)
                    sendBytes(
                        output,
                        200,
                        "OK",
                        if (method == "HEAD") ByteArray(0) else listing.toByteArray(StandardCharsets.UTF_8),
                        "text/html; charset=utf-8",
                        keepAlive
                    )
                    return
                }
                serveFileBytes(target, decodedRel, method == "HEAD", headers["range"], output, keepAlive, "DAV")
            }

            "PUT" -> {
                val existed = target.exists()
                val parent = target.parentFile
                if (parent != null && !parent.exists()) parent.mkdirs()
                val written = writeRequestBodyToFile(input, target, isChunked, contentLength)
                scanMedia(target)
                BridgeConfig.invalidateStorageCache()
                if (!target.name.startsWith("._") && target.name != ".DS_Store") {
                    AirBridgeApp.recordTransfer(decodedRel, "UP", written)
                }
                sendBytes(
                    output,
                    if (existed) 204 else 201,
                    if (existed) "No Content" else "Created",
                    ByteArray(0),
                    "text/plain",
                    keepAlive
                )
            }

            "MKCOL" -> {
                drainBody(input, isChunked, contentLength)
                if (target.exists()) {
                    sendText(output, 405, "Method Not Allowed", "Already exists\n", keepAlive)
                    return
                }
                val parent = target.parentFile
                if (parent == null || !parent.exists()) {
                    sendText(output, 409, "Conflict", "Missing parent\n", keepAlive)
                    return
                }
                val ok = target.mkdir()
                sendBytes(output, if (ok) 201 else 500, if (ok) "Created" else "Internal Server Error", ByteArray(0), "text/plain", keepAlive)
            }

            "DELETE" -> {
                drainBody(input, isChunked, contentLength)
                if (target.canonicalPath == rootDir.canonicalPath) {
                    sendText(output, 403, "Forbidden", "Cannot delete root\n", keepAlive)
                    return
                }
                if (!target.exists()) {
                    sendText(output, 404, "Not Found", "Not Found\n", keepAlive)
                    return
                }
                val ok = target.deleteRecursively()
                if (ok) {
                    scanMediaPath(target.absolutePath)
                    BridgeConfig.invalidateStorageCache()
                }
                if (ok && !target.name.startsWith("._") && target.name != ".DS_Store") {
                    AirBridgeApp.recordTransfer(decodedRel, "DEL", 0L)
                }
                sendBytes(output, if (ok) 204 else 500, if (ok) "No Content" else "Error", ByteArray(0), "text/plain", keepAlive)
            }

            "MOVE", "COPY" -> {
                drainBody(input, isChunked, contentLength)
                if (!target.exists()) {
                    sendText(output, 404, "Not Found", "Not Found\n", keepAlive)
                    return
                }
                val destHeader = headers["destination"]
                if (destHeader.isNullOrBlank()) {
                    sendText(output, 400, "Bad Request", "Missing Destination\n", keepAlive)
                    return
                }
                val destPath = extractDestinationPath(destHeader)
                val destFile = resolveSafeFile(urlDecodePath(destPath).trimStart('/'))
                if (destFile == null || destFile.canonicalPath == rootDir.canonicalPath) {
                    sendText(output, 403, "Forbidden", "Invalid destination\n", keepAlive)
                    return
                }
                val overwrite = headers["overwrite"]?.equals("F", ignoreCase = true) != true
                if (destFile.exists() && !overwrite) {
                    sendText(output, 412, "Precondition Failed", "Destination exists\n", keepAlive)
                    return
                }
                val destExisted = destFile.exists()
                if (destExisted) destFile.deleteRecursively()
                destFile.parentFile?.mkdirs()

                val ok = if (method == "MOVE") {
                    target.renameTo(destFile) || (copyRecursively(target, destFile) && target.deleteRecursively())
                } else {
                    copyRecursively(target, destFile)
                }
                if (ok) scanMedia(destFile)
                sendBytes(
                    output,
                    if (!ok) 500 else if (destExisted) 204 else 201,
                    if (!ok) "Error" else if (destExisted) "No Content" else "Created",
                    ByteArray(0),
                    "text/plain",
                    keepAlive
                )
            }

            "LOCK" -> {
                drainBody(input, isChunked, contentLength)
                val lockToken = "urn:uuid:${UUID.randomUUID()}"
                locks[lockToken] = DavLock(lockToken, decodedRel, System.currentTimeMillis() + 3600_000L)
                val xml = """<?xml version="1.0" encoding="utf-8"?>
<D:prop xmlns:D="DAV:">
  <D:lockdiscovery>
    <D:activelock>
      <D:locktype><D:write/></D:locktype>
      <D:lockscope><D:exclusive/></D:lockscope>
      <D:depth>0</D:depth>
      <D:owner><D:href>AirBridge-Mac</D:href></D:owner>
      <D:timeout>Second-3600</D:timeout>
      <D:locktoken><D:href>$lockToken</D:href></D:locktoken>
    </D:activelock>
  </D:lockdiscovery>
</D:prop>"""
                sendBytes(
                    output,
                    200,
                    "OK",
                    xml.toByteArray(StandardCharsets.UTF_8),
                    "application/xml; charset=utf-8",
                    keepAlive,
                    mapOf("Lock-Token" to "<$lockToken>")
                )
            }

            "UNLOCK" -> {
                drainBody(input, isChunked, contentLength)
                val tok = headers["lock-token"]?.trim()?.removePrefix("<")?.removeSuffix(">")
                if (tok != null) locks.remove(tok)
                sendBytes(output, 204, "No Content", ByteArray(0), "text/plain", keepAlive)
            }

            else -> {
                drainBody(input, isChunked, contentLength)
                sendText(output, 405, "Method Not Allowed", "Unsupported method\n", keepAlive)
            }
        }
    }

    private fun buildPropfindXml(davPath: String, target: File, depth: String): String {
        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        sb.append("<D:multistatus xmlns:D=\"DAV:\">\n")
        val stat = StatFs(rootDir.absolutePath)
        val avail = stat.availableBytes
        val used = (stat.totalBytes - avail).coerceAtLeast(0L)

        appendDavResponse(sb, normalizeHref(davPath, target.isDirectory), target, avail, used)

        if (target.isDirectory && depth != "0") {
            val base = davPath.trimEnd('/')
            val children = target.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase(Locale.US) })) ?: emptyList()
            for (child in children) {
                if (child.name == ".trash-storage") continue
                val encodedName = encodeSegment(child.name)
                val childHref = if (base.isEmpty() || base == "/") "/$encodedName" else "$base/$encodedName"
                appendDavResponse(sb, normalizeHref(childHref, child.isDirectory), child, avail, used)
            }
        }
        sb.append("</D:multistatus>\n")
        return sb.toString()
    }

    private fun appendDavResponse(sb: StringBuilder, href: String, file: File, availBytes: Long, usedBytes: Long) {
        val isDir = file.isDirectory
        val mtime = file.lastModified().coerceAtLeast(1000L)
        val rfcDate = formatHttpDate(mtime)
        val isoDate = formatIsoDate(mtime)
        val size = if (isDir) 0L else file.length()
        val etag = "\"${size}-${mtime}\""
        val name = xmlEscape(if (file.canonicalPath == rootDir.canonicalPath) Build.MODEL.ifBlank { "Android" } else file.name)

        sb.append("  <D:response>\n")
        sb.append("    <D:href>").append(xmlEscape(href)).append("</D:href>\n")
        sb.append("    <D:propstat>\n")
        sb.append("      <D:prop>\n")
        sb.append("        <D:displayname>").append(name).append("</D:displayname>\n")
        sb.append("        <D:getlastmodified>").append(rfcDate).append("</D:getlastmodified>\n")
        sb.append("        <D:creationdate>").append(isoDate).append("</D:creationdate>\n")
        sb.append("        <D:getetag>").append(etag).append("</D:getetag>\n")
        if (isDir) {
            sb.append("        <D:resourcetype><D:collection/></D:resourcetype>\n")
            sb.append("        <D:quota-available-bytes>").append(availBytes).append("</D:quota-available-bytes>\n")
            sb.append("        <D:quota-used-bytes>").append(usedBytes).append("</D:quota-used-bytes>\n")
        } else {
            sb.append("        <D:resourcetype/>\n")
            sb.append("        <D:getcontentlength>").append(size).append("</D:getcontentlength>\n")
            sb.append("        <D:getcontenttype>").append(guessMime(file.name)).append("</D:getcontenttype>\n")
        }
        sb.append("        <D:supportedlock><D:lockentry><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype></D:lockentry></D:supportedlock>\n")
        sb.append("      </D:prop>\n")
        sb.append("      <D:status>HTTP/1.1 200 OK</D:status>\n")
        sb.append("    </D:propstat>\n")
        sb.append("  </D:response>\n")
    }

    // ==================== FILE IO & HELPERS ====================

    private fun serveFileBytes(
        file: File,
        relPath: String,
        headOnly: Boolean,
        rangeHeader: String?,
        output: OutputStream,
        keepAlive: Boolean,
        directionTag: String
    ) {
        val len = file.length()
        val mtime = file.lastModified()
        var start = 0L
        var end = (len - 1L).coerceAtLeast(0L)
        var partial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true) && len > 0L) {
            val spec = rangeHeader.substring(6).trim().substringBefore(',')
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val sPart = spec.substring(0, dash).trim()
                val ePart = spec.substring(dash + 1).trim()
                if (sPart.isEmpty() && ePart.isNotEmpty()) {
                    val suffix = ePart.toLongOrNull() ?: 0L
                    start = (len - suffix).coerceAtLeast(0L)
                    end = len - 1L
                    partial = true
                } else if (sPart.isNotEmpty()) {
                    start = sPart.toLongOrNull() ?: 0L
                    end = if (ePart.isNotEmpty()) (ePart.toLongOrNull() ?: (len - 1L)) else (len - 1L)
                    end = end.coerceAtMost(len - 1L)
                    partial = true
                }
            }
            if (start > end || start < 0L || start >= len) {
                sendBytes(
                    output,
                    416,
                    "Range Not Satisfiable",
                    ByteArray(0),
                    "text/plain",
                    keepAlive,
                    mapOf("Content-Range" to "bytes */$len")
                )
                return
            }
        }

        val contentLen = if (len == 0L) 0L else (end - start + 1L)
        val status = if (partial) 206 else 200
        val reason = if (partial) "Partial Content" else "OK"

        val hdr = StringBuilder()
        hdr.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        hdr.append("Content-Type: ").append(guessMime(file.name)).append("\r\n")
        hdr.append("Content-Length: ").append(contentLen).append("\r\n")
        hdr.append("Accept-Ranges: bytes\r\n")
        hdr.append("Last-Modified: ").append(formatHttpDate(mtime)).append("\r\n")
        hdr.append("X-Mtime-Ms: ").append(mtime).append("\r\n")
        hdr.append("ETag: \"").append(len).append('-').append(mtime).append("\"\r\n")
        if (partial) {
            hdr.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n")
        }
        hdr.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n\r\n")
        output.write(hdr.toString().toByteArray(StandardCharsets.US_ASCII))

        if (!headOnly && contentLen > 0L) {
            FileInputStream(file).use { fis ->
                if (start > 0L) {
                    fis.channel.position(start)
                }
                val buf = ByteArray(128 * 1024)
                var remaining = contentLen
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = fis.read(buf, 0, toRead)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    remaining -= n
                }
            }
            if (!file.name.startsWith("._") && file.name != ".DS_Store") {
                AirBridgeApp.recordTransfer(relPath, directionTag, contentLen)
            }
        }
        output.flush()
    }

    private fun writeRequestBodyToFile(
        input: InputStream,
        dest: File,
        isChunked: Boolean,
        contentLength: Long
    ): Long {
        val tmp = File(dest.parentFile, ".airbridge_tmp_${UUID.randomUUID()}")
        var total = 0L
        try {
            FileOutputStream(tmp).use { fos ->
                if (isChunked) {
                    while (true) {
                        val sizeLine = readLineCrlf(input) ?: throw EOFException("Unexpected EOF in chunk")
                        val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: 0
                        if (chunkSize == 0) {
                            while (true) {
                                val trailer = readLineCrlf(input) ?: break
                                if (trailer.isEmpty()) break
                            }
                            break
                        }
                        val buf = ByteArray(minOf(chunkSize, 128 * 1024))
                        var rem = chunkSize
                        while (rem > 0) {
                            val n = input.read(buf, 0, minOf(buf.size, rem))
                            if (n < 0) throw EOFException("Unexpected EOF inside chunk")
                            fos.write(buf, 0, n)
                            total += n
                            rem -= n
                        }
                        readLineCrlf(input) // trailing CRLF after chunk data
                    }
                } else if (contentLength > 0L) {
                    val buf = ByteArray(128 * 1024)
                    var rem = contentLength
                    while (rem > 0L) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        if (n < 0) throw EOFException("Unexpected EOF in body")
                        fos.write(buf, 0, n)
                        total += n
                        rem -= n
                    }
                }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
        return total
    }

    private fun readBodyBytes(input: InputStream, isChunked: Boolean, contentLength: Long): ByteArray {
        val baos = ByteArrayOutputStream()
        if (isChunked) {
            while (true) {
                val sizeLine = readLineCrlf(input) ?: break
                val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: 0
                if (chunkSize == 0) {
                    while (true) {
                        val trailer = readLineCrlf(input) ?: break
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                val buf = ByteArray(minOf(chunkSize, 32 * 1024))
                var rem = chunkSize
                while (rem > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, rem))
                    if (n < 0) break
                    baos.write(buf, 0, n)
                    rem -= n
                }
                readLineCrlf(input)
            }
        } else if (contentLength > 0L) {
            val buf = ByteArray(32 * 1024)
            var rem = contentLength
            while (rem > 0L) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n < 0) break
                baos.write(buf, 0, n)
                rem -= n
            }
        }
        return baos.toByteArray()
    }

    private fun drainBody(input: InputStream, isChunked: Boolean, contentLength: Long) {
        if (!isChunked && contentLength <= 0L) return
        val buf = ByteArray(16 * 1024)
        if (isChunked) {
            readBodyBytes(input, true, 0L)
        } else {
            var rem = contentLength
            while (rem > 0L) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n < 0) break
                rem -= n
            }
        }
    }

    private fun readLineCrlf(input: InputStream): String? {
        val sb = StringBuilder()
        var prevCr = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (sb.isEmpty()) null else sb.toString()
            }
            if (b == '\n'.code) {
                if (prevCr && sb.isNotEmpty()) sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
            prevCr = (b == '\r'.code)
        }
    }

    private fun collectRecentPhotoThumbnails(limit: Int): JSONArray {
        val dirs = listOf("DCIM/Camera", "Pictures/Screenshots")
        val candidates = ArrayList<File>()
        for (relDir in dirs) {
            val dir = File(rootDir, relDir)
            if (!dir.exists() || !dir.isDirectory) continue
            dir.listFiles()?.forEach { f ->
                if (f.isFile) {
                    val lower = f.name.lowercase(Locale.US)
                    if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".heic")) {
                        candidates.add(f)
                    }
                }
            }
        }
        candidates.sortByDescending { it.lastModified() }
        val basePath = rootDir.canonicalPath
        val arr = JSONArray()
        for (file in candidates.take(limit)) {
            val thumbB64 = try {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                var sample = 1
                val maxDim = maxOf(opts.outWidth, opts.outHeight)
                while (maxDim / sample > 360) sample *= 2
                val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = BitmapFactory.decodeFile(file.absolutePath, decOpts)
                if (bmp != null) {
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 76, out)
                    bmp.recycle()
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                } else {
                    ""
                }
            } catch (_: Throwable) {
                ""
            }
            if (thumbB64.isEmpty()) continue
            val rel = file.canonicalPath.removePrefix(basePath).trimStart('/')
            arr.put(
                JSONObject()
                    .put("path", rel)
                    .put("name", file.name)
                    .put("size", file.length())
                    .put("mtimeMs", file.lastModified())
                    .put("thumbBase64", thumbB64)
            )
        }
        return arr
    }

    private fun resolveSafeFile(rel: String): File? {
        val clean = rel.trimStart('/')
        val candidate = if (clean.isEmpty()) rootDir else File(rootDir, clean)
        val canon = candidate.canonicalFile
        val rootPath = rootDir.canonicalPath
        if (canon.path != rootPath && !canon.path.startsWith("$rootPath${File.separator}")) {
            return null
        }
        return canon
    }

    private fun shouldIgnoreSyncEntry(name: String): Boolean {
        return name == ".DS_Store" || name == ".nomedia" || name == ".thumbnails" ||
            name.startsWith("._") || name == ".trash-storage" || name == "AirBridgeTrash" || name.startsWith(".airbridge_tmp_")
    }

    private fun extractDestinationPath(destHeader: String): String {
        val trimmed = destHeader.trim()
        val pathOnly = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            val idx = trimmed.indexOf('/', trimmed.indexOf("://") + 3)
            if (idx >= 0) trimmed.substring(idx) else "/"
        } else {
            trimmed
        }
        return if (pathOnly.startsWith("/dav")) {
            val stripped = pathOnly.removePrefix("/dav")
            if (stripped.isEmpty()) "/" else stripped
        } else {
            pathOnly
        }
    }

    private fun copyRecursively(src: File, dst: File): Boolean {
        return try {
            if (src.isDirectory) {
                dst.mkdirs()
                src.listFiles()?.forEach { child ->
                    if (!copyRecursively(child, File(dst, child.name))) return false
                }
                true
            } else {
                src.inputStream().use { ins ->
                    dst.outputStream().use { outs ->
                        ins.copyTo(outs, 128 * 1024)
                    }
                }
                dst.setLastModified(src.lastModified())
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun scanMedia(file: File) {
        try {
            if (file.isFile) {
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), null, null)
            }
        } catch (_: Throwable) {
        }
    }

    private fun scanMediaPath(absPath: String) {
        try {
            MediaScannerConnection.scanFile(context, arrayOf(absPath), null, null)
        } catch (_: Throwable) {
        }
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sendJson(output: OutputStream, status: Int, json: String, keepAlive: Boolean = true) {
        sendBytes(output, status, reasonPhrase(status), json.toByteArray(StandardCharsets.UTF_8), "application/json; charset=utf-8", keepAlive)
    }

    private fun sendText(
        output: OutputStream,
        status: Int,
        reason: String,
        text: String,
        keepAlive: Boolean = true,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        sendBytes(output, status, reason, text.toByteArray(StandardCharsets.UTF_8), "text/plain; charset=utf-8", keepAlive, extraHeaders)
    }

    private fun sendBytes(
        output: OutputStream,
        status: Int,
        reason: String,
        body: ByteArray,
        contentType: String,
        keepAlive: Boolean,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        sb.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n")
        for ((k, v) in extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun reasonPhrase(code: Int): String = when (code) {
        200 -> "OK"
        201 -> "Created"
        204 -> "No Content"
        207 -> "Multi-Status"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        500 -> "Internal Server Error"
        else -> "Status"
    }

    private fun parseQuery(q: String): Map<String, String> {
        if (q.isEmpty()) return emptyMap()
        val map = HashMap<String, String>()
        for (pair in q.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun urlDecodePath(p: String): String {
        val parts = p.split('/')
        return parts.joinToString("/") { seg ->
            if (seg.isEmpty()) "" else URLDecoder.decode(seg.replace("+", "%2B"), "UTF-8")
        }
    }

    private fun encodeSegment(s: String): String =
        URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun normalizeHref(path: String, isDir: Boolean): String {
        val parts = path.split('/').filter { it.isNotEmpty() }
        val encoded = if (parts.isEmpty()) "/" else "/" + parts.joinToString("/") { encodeSegment(URLDecoder.decode(it.replace("+", "%2B"), "UTF-8")) }
        return if (isDir && !encoded.endsWith("/")) "$encoded/" else encoded
    }

    private fun xmlEscape(s: String): String = buildString(s.length) {
        for (ch in s) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    private fun formatHttpDate(millis: Long): String = httpDateFmt.get()!!.format(Date(millis))

    private fun formatIsoDate(millis: Long): String = isoDateFmt.get()!!.format(Date(millis))

    private fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic" -> "image/heic"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "pdf" -> "application/pdf"
            "txt", "md", "log" -> "text/plain; charset=utf-8"
            "json" -> "application/json"
            "xml" -> "application/xml"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            else -> "application/octet-stream"
        }
    }

    private fun buildHtmlDirectoryListing(davPath: String, dir: File): String {
        val children = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase(Locale.US) })) ?: emptyList()
        val sb = StringBuilder("<html><body><h2>AirBridge: ${xmlEscape(davPath)}</h2><ul>")
        for (c in children) {
            val slash = if (c.isDirectory) "/" else ""
            sb.append("<li><a href=\"${encodeSegment(c.name)}$slash\">${xmlEscape(c.name)}$slash</a></li>")
        }
        sb.append("</ul></body></html>")
        return sb.toString()
    }
}
