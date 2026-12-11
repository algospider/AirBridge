package com.algospider.airbridge.net

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.OpenableColumns
import com.algospider.airbridge.AirBridgeApp
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.MacEntry
import com.algospider.airbridge.config.MacOverview
import com.algospider.airbridge.config.MacPeerInfo
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object MacApiClient {

    fun fetchInfo(peer: MacPeerInfo, token: String): MacOverview {
        val conn = (URL("http://${peer.host}:${peer.port}/api/v1/mac/info").openConnection() as HttpURLConnection).apply {
            setRequestProperty("X-AirBridge-Token", token)
            connectTimeout = 4000
            readTimeout = 8000
        }
        try {
            if (conn.responseCode >= 300) throw RuntimeException("HTTP ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val scArr = json.optJSONArray("shortcuts")
            val sc = ArrayList<String>()
            if (scArr != null) {
                for (i in 0 until scArr.length()) {
                    sc.add(scArr.getJSONObject(i).getString("name"))
                }
            }
            return MacOverview(
                name = json.optString("name", peer.name),
                platform = json.optString("platform", "macOS"),
                freeBytes = json.optLong("freeBytes", 0L),
                totalBytes = json.optLong("totalBytes", 0L),
                shortcuts = sc
            )
        } finally {
            conn.disconnect()
        }
    }

    fun fetchList(peer: MacPeerInfo, token: String, relPath: String, sort: String = "name"): List<MacEntry> {
        val enc = URLEncoder.encode(relPath, "UTF-8")
        val conn = (URL("http://${peer.host}:${peer.port}/api/v1/mac/list?path=$enc&sort=$sort").openConnection() as HttpURLConnection).apply {
            setRequestProperty("X-AirBridge-Token", token)
            connectTimeout = 4000
            readTimeout = 12000
        }
        try {
            if (conn.responseCode >= 300) throw RuntimeException("HTTP ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val arr = json.getJSONArray("entries")
            val list = ArrayList<MacEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                list.add(
                    MacEntry(
                        name = item.getString("name"),
                        path = item.getString("path"),
                        isDir = item.getBoolean("isDir"),
                        size = item.optLong("size", 0L),
                        mtimeMs = item.optLong("mtimeMs", 0L)
                    )
                )
            }
            return list
        } finally {
            conn.disconnect()
        }
    }

    fun downloadFile(context: Context, peer: MacPeerInfo, token: String, entry: MacEntry): File {
        val enc = URLEncoder.encode(entry.path, "UTF-8")
        val conn = (URL("http://${peer.host}:${peer.port}/api/v1/mac/file?path=$enc").openConnection() as HttpURLConnection).apply {
            setRequestProperty("X-AirBridge-Token", token)
            connectTimeout = 5000
            readTimeout = 60000
        }
        val destDir = File(BridgeConfig.getRootDir(), "AirBridgeDrop")
        destDir.mkdirs()
        val safeName = entry.name.replace('/', '_').ifBlank { "file" }
        val destFile = File(destDir, safeName)
        val tmpFile = File(destDir, ".airbridge_tmp_${java.util.UUID.randomUUID()}")
        try {
            if (conn.responseCode >= 300) throw RuntimeException("HTTP ${conn.responseCode}")
            var total = 0L
            conn.inputStream.use { ins ->
                FileOutputStream(tmpFile).use { fos ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        total += n
                    }
                }
            }
            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                tmpFile.copyTo(destFile, overwrite = true)
                tmpFile.delete()
            }
            val hdrMtime = conn.getHeaderField("X-Mtime-Ms")?.toLongOrNull() ?: entry.mtimeMs
            if (hdrMtime > 0L) destFile.setLastModified(hdrMtime)
            if (!BridgeConfig.isDropHiddenFromGallery(context)) {
                MediaScannerConnection.scanFile(context, arrayOf(destFile.absolutePath), null, null)
            }
            AirBridgeApp.recordTransfer("Mac:$safeName", "DOWN", total)
            return destFile
        } catch (t: Throwable) {
            tmpFile.delete()
            throw t
        } finally {
            conn.disconnect()
        }
    }

    fun uploadUri(context: Context, peer: MacPeerInfo, token: String, uri: Uri, macDir: String): Pair<String, Long> {
        var name = "upload_${System.currentTimeMillis()}"
        var size = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (nIdx >= 0) name = c.getString(nIdx) ?: name
                if (sIdx >= 0) size = c.getLong(sIdx)
            }
        }
        val remoteRel = if (macDir.isBlank()) "PhoneSync/Drop/$name" else "$macDir/$name"
        val enc = URLEncoder.encode(remoteRel, "UTF-8")
        val conn = (URL("http://${peer.host}:${peer.port}/api/v1/mac/file?path=$enc").openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            setRequestProperty("X-AirBridge-Token", token)
            if (size >= 0) setFixedLengthStreamingMode(size) else setChunkedStreamingMode(64 * 1024)
            connectTimeout = 5000
            readTimeout = 60000
        }
        var sent = 0L
        try {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                conn.outputStream.use { out ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        sent += n
                    }
                }
            }
            if (conn.responseCode >= 300) throw RuntimeException("HTTP ${conn.responseCode}")
            AirBridgeApp.recordTransfer("Mac:$remoteRel", "UP", sent)
            return name to sent
        } finally {
            conn.disconnect()
        }
    }
}
