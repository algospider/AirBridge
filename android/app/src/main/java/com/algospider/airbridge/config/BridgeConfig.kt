package com.algospider.airbridge.config

import android.content.Context
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

object BridgeConfig {
    private const val PREFS_NAME = "airbridge_prefs"
    private const val KEY_PORT = "port"
    private const val KEY_AUTO_START = "auto_start"
    private const val KEY_WAS_RUNNING = "was_running"
    private const val KEY_SKIP_NOMEDIA = "skip_nomedia"
    private const val KEY_HIDE_DROP_GALLERY = "hide_drop_gallery"

    const val DEFAULT_PORT = 8787

    fun getOrCreateToken(context: Context): String {
        val tokenFile = File(context.filesDir, "token")
        if (tokenFile.exists()) {
            val existing = tokenFile.readText().trim()
            if (existing.length >= 24) return existing
        }
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        tokenFile.writeText(token)
        tokenFile.setReadable(false, false)
        tokenFile.setReadable(true, true)
        return token
    }

    fun getPort(context: Context): Int =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getInt(KEY_PORT, DEFAULT_PORT)

    fun isSkipNomedia(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SKIP_NOMEDIA, true)

    fun setSkipNomedia(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SKIP_NOMEDIA, enabled)
            .apply()
    }

    fun isDropHiddenFromGallery(context: Context): Boolean {
        val nomedia = File(File(getRootDir(), "AirBridgeDrop"), ".nomedia")
        return nomedia.exists() ||
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_HIDE_DROP_GALLERY, false)
    }

    fun setDropHiddenFromGallery(context: Context, hide: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HIDE_DROP_GALLERY, hide)
            .apply()
        val drop = File(getRootDir(), "AirBridgeDrop")
        if (!drop.exists()) drop.mkdirs()
        val marker = File(drop, ".nomedia")
        try {
            if (hide) {
                if (!marker.exists()) marker.createNewFile()
            } else {
                if (marker.exists()) marker.delete()
            }
            MediaScannerConnection.scanFile(context, arrayOf(drop.absolutePath), null, null)
        } catch (_: Throwable) {
        }
    }

    fun probeMacPeer(host: String, port: Int = 8788, timeoutMs: Int = 2000, token: String? = null): MacPeerInfo? {
        val clean = host.trim()
        if (clean.isEmpty()) return null
        val conn = try {
            (URL("http://$clean:$port/health").openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
            }
        } catch (_: Throwable) {
            return null
        }
        val basePeer = try {
            if (conn.responseCode != 200) return null
            val obj = JSONObject(conn.inputStream.bufferedReader().readText())
            if (obj.optString("role") != "mac" || !obj.optBoolean("ok", false)) return null
            MacPeerInfo(
                host = clean,
                port = port,
                name = obj.optString("name", "Mac").ifBlank { "Mac" },
                shareRoot = ""
            )
        } catch (_: Throwable) {
            return null
        } finally {
            conn.disconnect()
        }
        if (!token.isNullOrBlank()) {
            val authConn = try {
                (URL("http://$clean:$port/api/v1/mac/info").openConnection() as HttpURLConnection).apply {
                    setRequestProperty("X-AirBridge-Token", token)
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                }
            } catch (_: Throwable) {
                return null
            }
            try {
                if (authConn.responseCode != 200) return null
                val info = JSONObject(authConn.inputStream.bufferedReader().readText())
                return basePeer.copy(
                    name = info.optString("name", basePeer.name).ifBlank { basePeer.name },
                    mediaPort = info.optInt("mediaPort", 8789),
                    shareRoot = info.optString("shareRoot", "")
                )
            } catch (_: Throwable) {
                return null
            } finally {
                authConn.disconnect()
            }
        }
        return basePeer
    }

    fun isAutoStart(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_START, false)

    fun saveMacPeer(context: Context, peer: MacPeerInfo) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("mac_host", peer.host)
            .putInt("mac_port", peer.port)
            .putInt("mac_media_port", peer.mediaPort)
            .putString("mac_name", peer.name)
            .putString("mac_root", peer.shareRoot)
            .apply()
    }

    fun getMacPeer(context: Context): MacPeerInfo {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return MacPeerInfo(
            host = sp.getString("mac_host", "").orEmpty(),
            port = sp.getInt("mac_port", 8788),
            mediaPort = sp.getInt("mac_media_port", 8789),
            name = sp.getString("mac_name", "Mac").orEmpty(),
            shareRoot = sp.getString("mac_root", "").orEmpty()
        )
    }

    fun setAutoStart(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_START, enabled)
            .apply()
    }

    fun setWasRunning(context: Context, running: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WAS_RUNNING, running)
            .apply()
    }

    fun wasRunning(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_WAS_RUNNING, true)

    fun hasStoragePermission(): Boolean = Environment.isExternalStorageManager()

    fun getRootDir(): File = Environment.getExternalStorageDirectory()

    fun getWifiIpAddress(context: Context): String {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            val caps = if (network != null) cm.getNetworkCapabilities(network) else null
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                val lp: LinkProperties? = cm.getLinkProperties(network)
                val v4 = lp?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
                if (!v4.isNullOrBlank()) return v4
            }
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                if (iface.name.startsWith("wlan") || iface.name.startsWith("ap")) {
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            return addr.hostAddress ?: "0.0.0.0"
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return "0.0.0.0"
    }

    fun getBatteryInfo(context: Context): Pair<Int, Boolean> {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return level to bm.isCharging
    }

    @Volatile
    private var cachedFolderBreakdown: LongArray? = null
    private val lastFolderScanMs = AtomicLong(0L)
    private const val FOLDER_CACHE_TTL_MS = 30_000L

    fun invalidateStorageCache() {
        lastFolderScanMs.set(0L)
    }

    fun collectStorageStats(forceRefresh: Boolean = false): StorageStats {
        val root = getRootDir()
        val stat = StatFs(root.absolutePath)
        val total = stat.totalBytes
        val free = stat.availableBytes
        val used = (total - free).coerceAtLeast(0L)

        fun quickDirSize(name: String): Long {
            val dir = File(root, name)
            if (!dir.exists() || !dir.isDirectory) return 0L
            var sum = 0L
            val stack = ArrayDeque<File>()
            stack.add(dir)
            var visited = 0
            while (stack.isNotEmpty() && visited < 20000) {
                val cur = stack.removeLast()
                val children = cur.listFiles() ?: continue
                for (child in children) {
                    visited++
                    if (child.isDirectory) stack.add(child) else sum += child.length()
                }
            }
            return sum
        }

        val now = System.currentTimeMillis()
        val sizes = if (!forceRefresh && cachedFolderBreakdown != null && (now - lastFolderScanMs.get()) < FOLDER_CACHE_TTL_MS) {
            cachedFolderBreakdown!!
        } else {
            val arr = longArrayOf(
                quickDirSize("DCIM"),
                quickDirSize("Download"),
                quickDirSize("Documents"),
                quickDirSize("Pictures")
            )
            cachedFolderBreakdown = arr
            lastFolderScanMs.set(now)
            arr
        }

        val clutter = mutableListOf<Pair<String, Long>>()
        root.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".xml", ignoreCase = true)) {
                clutter.add(f.name to f.length())
            }
        }
        clutter.sortBy { it.first }

        return StorageStats(
            totalBytes = total,
            freeBytes = free,
            usedBytes = used,
            dcimBytes = sizes[0],
            downloadBytes = sizes[1],
            documentsBytes = sizes[2],
            picturesBytes = sizes[3],
            clutterFiles = clutter
        )
    }

    fun ensureDefaultFolders() {
        val drop = File(getRootDir(), "AirBridgeDrop")
        if (!drop.exists()) drop.mkdirs()
    }

    fun isSafeChildPath(root: File, rel: String): Boolean {
        val clean = rel.trimStart('/')
        val candidate = if (clean.isEmpty()) root else File(root, clean)
        val canon = candidate.canonicalFile
        val rootPath = root.canonicalPath
        return canon.path == rootPath || canon.path.startsWith("$rootPath${File.separator}")
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return "%.1f KB".format(kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return "%.1f MB".format(mb)
        val gb = mb / 1024.0
        return "%.1f GB".format(gb)
    }
}
