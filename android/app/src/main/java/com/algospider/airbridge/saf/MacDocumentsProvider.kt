package com.algospider.airbridge.saf

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import com.algospider.airbridge.R
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.MacPeerInfo
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.system.ErrnoException
import android.system.OsConstants
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Exposes the paired Mac's shared storage directly inside Android's system Files app
 * (SAF / DocumentsUI) with on-demand HTTP Range streaming and no local media backup.
 */
class MacDocumentsProvider : DocumentsProvider() {

    private data class RemoteStat(
        val name: String,
        val path: String,
        val isDir: Boolean,
        val size: Long,
        val mtimeMs: Long,
        val mime: String
    )

    private data class CachedDir(val items: List<RemoteStat>, val ts: Long)
    private data class CachedStat(val item: RemoteStat, val ts: Long)

    private val dirCache = ConcurrentHashMap<String, CachedDir>()
    private val statCache = ConcurrentHashMap<String, CachedStat>()
    private val ioExecutor = Executors.newCachedThreadPool()

    private val proxyThread: HandlerThread by lazy {
        HandlerThread("AirBridge-SAF-IO").apply { start() }
    }
    private val proxyHandler: Handler by lazy { Handler(proxyThread.looper) }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val ctx = context ?: return MatrixCursor(resolveRootProjection(projection))
        val peer = BridgeConfig.getMacPeer(ctx)
        val token = BridgeConfig.getOrCreateToken(ctx)

        var freeBytes = -1L
        var totalBytes = -1L
        var isLive = false
        var macLabel = peer.name.ifBlank { "Mac" }

        if (peer.isConfigured) {
            try {
                val info = fetchMacInfoJson(peer, token, timeoutMs = 1500)
                if (info != null) {
                    isLive = true
                    freeBytes = info.optLong("freeBytes", -1L)
                    totalBytes = info.optLong("totalBytes", -1L)
                    macLabel = info.optString("name", macLabel).ifBlank { macLabel }
                }
            } catch (_: Throwable) {
            }
        }

        val cursor = MatrixCursor(resolveRootProjection(projection))
        cursor.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_DOCUMENT_ID, docIdForPath(""))
            add(Root.COLUMN_TITLE, "Mac · $macLabel")
            add(Root.COLUMN_MIME_TYPES, "*/*")
            add(
                Root.COLUMN_SUMMARY,
                when {
                    isLive -> "${peer.host} · Wireless Mac Drive · No photo backup"
                    peer.isConfigured -> "${peer.host} · Offline — open AirBridge on Mac"
                    else -> "Not paired — open AirBridge on Mac"
                }
            )
            add(
                Root.COLUMN_FLAGS,
                Root.FLAG_LOCAL_ONLY or
                    Root.FLAG_SUPPORTS_CREATE or
                    Root.FLAG_SUPPORTS_IS_CHILD or
                    Root.FLAG_SUPPORTS_SEARCH
            )
            add(Root.COLUMN_QUERY_ARGS, DocumentsContract.QUERY_ARG_DISPLAY_NAME)
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            if (freeBytes >= 0L) {
                add(Root.COLUMN_AVAILABLE_BYTES, freeBytes)
            }
            if (totalBytes > 0L) {
                add(Root.COLUMN_CAPACITY_BYTES, totalBytes)
            }
        }
        return cursor
    }

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean {
        val parentRel = relPathFromDocId(parentDocumentId)
        val childRel = relPathFromDocId(documentId)
        if (parentRel.isEmpty()) return true
        return childRel == parentRel || childRel.startsWith("$parentRel/")
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val ctx = context ?: throw FileNotFoundException("No context")
        val rel = relPathFromDocId(documentId)
        val cursor = MatrixCursor(resolveDocProjection(projection))
        if (rel.isEmpty()) {
            val peer = BridgeConfig.getMacPeer(ctx)
            addRow(
                cursor,
                RemoteStat(
                    name = "AirBridge · ${peer.name.ifBlank { "Mac" }}",
                    path = "",
                    isDir = true,
                    size = 0L,
                    mtimeMs = System.currentTimeMillis(),
                    mime = Document.MIME_TYPE_DIR
                )
            )
            return cursor
        }
        val peer = BridgeConfig.getMacPeer(ctx)
        if (!peer.isConfigured) throw FileNotFoundException("Mac not connected")
        val token = BridgeConfig.getOrCreateToken(ctx)
        val item = fetchRemoteStat(peer, token, rel) ?: throw FileNotFoundException("Not found: $rel")
        addRow(cursor, item)
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String?,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val ctx = context ?: throw FileNotFoundException("No context")
        val rel = relPathFromDocId(parentDocumentId)
        val cursor = MatrixCursor(resolveDocProjection(projection))
        val peer = BridgeConfig.getMacPeer(ctx)
        val notifyUri = DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocumentId ?: docIdForPath(""))
        cursor.setNotificationUri(ctx.contentResolver, notifyUri)

        if (!peer.isConfigured) {
            cursor.extras = Bundle().apply {
                putString(DocumentsContract.EXTRA_ERROR, "Open AirBridge on your Mac to connect wirelessly.")
            }
            return cursor
        }

        val token = BridgeConfig.getOrCreateToken(ctx)
        try {
            val items = fetchRemoteChildren(peer, token, rel)
            for (item in items) {
                addRow(cursor, item)
            }
        } catch (t: Throwable) {
            cursor.extras = Bundle().apply {
                putString(
                    DocumentsContract.EXTRA_ERROR,
                    "Mac offline (${peer.host}:${peer.port}) — start AirBridge on Mac and retry."
                )
            }
        }
        return cursor
    }

    override fun createDocument(parentDocumentId: String?, mimeType: String?, displayName: String?): String {
        val ctx = context ?: throw FileNotFoundException("No context")
        val peer = BridgeConfig.getMacPeer(ctx)
        if (!peer.isConfigured) throw FileNotFoundException("Mac offline")
        val token = BridgeConfig.getOrCreateToken(ctx)

        val safeName = (displayName ?: "Untitled").replace("/", "_").trim()
        val parentRel = relPathFromDocId(parentDocumentId)
        val targetRel = if (parentRel.isEmpty()) "PhoneSync/Drop/$safeName" else "$parentRel/$safeName"

        if (mimeType == Document.MIME_TYPE_DIR) {
            val enc = URLEncoder.encode(targetRel, "UTF-8")
            val conn = openHttp(peer, token, "/api/v1/mac/mkdir?path=$enc", "POST")
            try {
                if (conn.responseCode >= 300) throw FileNotFoundException("mkdir HTTP ${conn.responseCode}")
            } finally {
                conn.disconnect()
            }
        } else {
            val enc = URLEncoder.encode(targetRel, "UTF-8")
            val conn = openHttp(peer, token, "/api/v1/mac/file?path=$enc", "PUT").apply {
                doOutput = true
                setFixedLengthStreamingMode(0L)
            }
            try {
                conn.outputStream.use { }
                if (conn.responseCode >= 300) throw FileNotFoundException("create HTTP ${conn.responseCode}")
            } finally {
                conn.disconnect()
            }
        }

        invalidateCache(parentRel, targetRel)
        notifyParent(ctx, parentDocumentId)
        return docIdForPath(targetRel)
    }

    override fun deleteDocument(documentId: String?) {
        val ctx = context ?: throw FileNotFoundException("No context")
        val rel = relPathFromDocId(documentId)
        if (rel.isEmpty() || !rel.contains('/')) {
            throw FileNotFoundException("Cannot delete root Mac folder")
        }
        val peer = BridgeConfig.getMacPeer(ctx)
        if (!peer.isConfigured) throw FileNotFoundException("Mac offline")
        val token = BridgeConfig.getOrCreateToken(ctx)

        val enc = URLEncoder.encode(rel, "UTF-8")
        val conn = openHttp(peer, token, "/api/v1/mac/file?path=$enc", "DELETE")
        try {
            if (conn.responseCode >= 300) throw FileNotFoundException("delete HTTP ${conn.responseCode}")
        } finally {
            conn.disconnect()
        }
        val parentRel = rel.substringBeforeLast('/', "")
        invalidateCache(parentRel, rel)
        notifyParent(ctx, docIdForPath(parentRel))
    }

    override fun renameDocument(documentId: String?, displayName: String?): String {
        val ctx = context ?: throw FileNotFoundException("No context")
        val rel = relPathFromDocId(documentId)
        val safeName = displayName?.replace("/", "_")?.trim().orEmpty()
        if (rel.isEmpty() || !rel.contains('/') || safeName.isEmpty()) {
            throw FileNotFoundException("Cannot rename root or empty name")
        }
        val peer = BridgeConfig.getMacPeer(ctx)
        if (!peer.isConfigured) throw FileNotFoundException("Mac offline")
        val token = BridgeConfig.getOrCreateToken(ctx)

        val payload = JSONObject().put("path", rel).put("name", safeName).toString().toByteArray(Charsets.UTF_8)
        val conn = openHttp(peer, token, "/api/v1/mac/rename", "POST", 8000).apply {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(payload.size.toLong())
        }
        val newRel = try {
            conn.outputStream.use { it.write(payload) }
            if (conn.responseCode >= 300) throw FileNotFoundException("rename HTTP ${conn.responseCode}")
            JSONObject(conn.inputStream.bufferedReader().readText()).getString("path")
        } finally {
            conn.disconnect()
        }
        val parentRel = rel.substringBeforeLast('/', "")
        invalidateCache(parentRel, rel)
        invalidateCache(parentRel, newRel)
        notifyParent(ctx, docIdForPath(parentRel))
        return docIdForPath(newRel)
    }

    override fun querySearchDocuments(
        rootId: String,
        projection: Array<out String>?,
        queryArgs: Bundle
    ): Cursor {
        val displayQuery = queryArgs.getString(DocumentsContract.QUERY_ARG_DISPLAY_NAME).orEmpty()
        if (displayQuery.isBlank()) {
            return MatrixCursor(resolveDocProjection(projection))
        }
        return querySearchDocuments(rootId, displayQuery, projection)
    }

    override fun querySearchDocuments(
        rootId: String?,
        query: String?,
        projection: Array<out String>?
    ): Cursor {
        val ctx = context ?: return MatrixCursor(resolveDocProjection(projection))
        val cursor = MatrixCursor(resolveDocProjection(projection))
        val q = query?.trim().orEmpty()
        val peer = BridgeConfig.getMacPeer(ctx)
        if (q.isEmpty() || !peer.isConfigured) return cursor
        val token = BridgeConfig.getOrCreateToken(ctx)
        val enc = URLEncoder.encode(q, "UTF-8")
        val conn = openHttp(peer, token, "/api/v1/mac/search?q=$enc", "GET", 8000)
        try {
            if (conn.responseCode >= 300) return cursor
            val arr = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("entries")
            for (i in 0 until arr.length()) {
                addRow(cursor, parseStatObj(arr.getJSONObject(i)))
            }
        } catch (_: Throwable) {
        } finally {
            conn.disconnect()
        }
        return cursor
    }

    override fun openDocument(
        documentId: String?,
        mode: String?,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("No context")
        val rel = relPathFromDocId(documentId)
        if (rel.isEmpty()) throw FileNotFoundException("Cannot open directory as stream")
        val peer = BridgeConfig.getMacPeer(ctx)
        if (!peer.isConfigured) throw FileNotFoundException("Mac offline")
        val token = BridgeConfig.getOrCreateToken(ctx)
        val reqMode = mode ?: "r"
        val isWrite = reqMode.contains("w")

        if (!isWrite) {
            val st = fetchRemoteStat(peer, token, rel) ?: throw FileNotFoundException("File missing: $rel")
            val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            val callback = MacRangeProxyCallback(peer, token, rel, st.size, signal)
            return sm.openProxyFileDescriptor(ParcelFileDescriptor.parseMode(reqMode), callback, proxyHandler)
        }

        val uploadDir = File(ctx.cacheDir, "saf_uploads").apply { mkdirs() }
        val tmp = File(uploadDir, "${UUID.randomUUID()}_${rel.substringAfterLast('/')}")
        if (!reqMode.contains("t")) {
            // Download current content first when appending or modifying in-place
            try {
                downloadToLocalFile(peer, token, rel, tmp)
            } catch (_: Throwable) {
            }
        } else {
            tmp.createNewFile()
        }

        val pfdMode = ParcelFileDescriptor.parseMode(reqMode)
        return ParcelFileDescriptor.open(tmp, pfdMode, proxyHandler) { err ->
            if (err == null) {
                ioExecutor.execute {
                    try {
                        uploadLocalFile(peer, token, rel, tmp)
                        val parentRel = rel.substringBeforeLast('/', "")
                        invalidateCache(parentRel, rel)
                        notifyParent(ctx, docIdForPath(parentRel))
                    } catch (_: Throwable) {
                    } finally {
                        tmp.delete()
                    }
                }
            } else {
                tmp.delete()
            }
        }
    }

    private class MacRangeProxyCallback(
        private val peer: MacPeerInfo,
        private val token: String,
        private val relPath: String,
        private val fileSize: Long,
        private val signal: CancellationSignal?
    ) : ProxyFileDescriptorCallback() {

        private var bufStart = -1L
        private var bufLen = 0
        private var buffer = ByteArray(0)
        private val blockSize = 512 * 1024L

        override fun onGetSize(): Long = fileSize

        override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
            if (signal?.isCanceled == true) throw ErrnoException("onRead", OsConstants.ECANCELED)
            if (offset >= fileSize || size <= 0) return 0

            val toRead = minOf(size.toLong(), fileSize - offset).toInt()
            if (bufStart >= 0 && offset >= bufStart && offset < bufStart + bufLen) {
                val offInBuf = (offset - bufStart).toInt()
                val avail = bufLen - offInBuf
                if (avail >= toRead) {
                    System.arraycopy(buffer, offInBuf, data, 0, toRead)
                    return toRead
                }
            }

            // Fetch a aligned read-ahead chunk (up to 512 KB, or larger if single read demands)
            val fetchLen = maxOf(blockSize, toRead.toLong())
            val reqEnd = minOf(fileSize - 1, offset + fetchLen - 1)
            val enc = URLEncoder.encode(relPath, "UTF-8")
            val conn = (URL("http://${peer.host}:${peer.port}/api/v1/mac/file?path=$enc").openConnection() as HttpURLConnection).apply {
                setRequestProperty("X-AirBridge-Token", token)
                setRequestProperty("Range", "bytes=$offset-$reqEnd")
                connectTimeout = 4000
                readTimeout = 20000
            }
            return try {
                val code = conn.responseCode
                if (code >= 400) {
                    conn.disconnect()
                    throw ErrnoException("onRead", OsConstants.EIO)
                }
                val chunk = conn.inputStream.use { it.readBytes() }
                bufStart = offset
                bufLen = chunk.size
                buffer = chunk
                val copyLen = minOf(toRead, chunk.size)
                if (copyLen > 0) System.arraycopy(chunk, 0, data, 0, copyLen)
                copyLen
            } catch (e: ErrnoException) {
                throw e
            } catch (_: Throwable) {
                conn.disconnect()
                throw ErrnoException("onRead", OsConstants.EIO)
            }
        }

        override fun onRelease() {
            buffer = ByteArray(0)
            bufLen = 0
            bufStart = -1L
        }
    }

    private fun openHttp(peer: MacPeerInfo, token: String, pathAndQuery: String, method: String, timeoutMs: Int = 5000): HttpURLConnection {
        return (URL("http://${peer.host}:${peer.port}$pathAndQuery").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            setRequestProperty("X-AirBridge-Token", token)
            connectTimeout = minOf(timeoutMs, 3000)
            readTimeout = timeoutMs
        }
    }

    private fun fetchMacInfoJson(peer: MacPeerInfo, token: String, timeoutMs: Int): JSONObject? {
        val conn = openHttp(peer, token, "/api/v1/mac/info", "GET", timeoutMs)
        return try {
            if (conn.responseCode >= 300) null else JSONObject(conn.inputStream.bufferedReader().readText())
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchRemoteStat(peer: MacPeerInfo, token: String, rel: String): RemoteStat? {
        val now = System.currentTimeMillis()
        statCache[rel]?.let { if (now - it.ts < 1500L) return it.item }
        val enc = URLEncoder.encode(rel, "UTF-8")
        val conn = openHttp(peer, token, "/api/v1/mac/stat?path=$enc", "GET", 5000)
        try {
            if (conn.responseCode >= 300) return null
            val obj = JSONObject(conn.inputStream.bufferedReader().readText())
            val st = parseStatObj(obj)
            statCache[rel] = CachedStat(st, now)
            return st
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchRemoteChildren(peer: MacPeerInfo, token: String, rel: String): List<RemoteStat> {
        val now = System.currentTimeMillis()
        dirCache[rel]?.let { if (now - it.ts < 1500L) return it.items }
        val enc = URLEncoder.encode(rel, "UTF-8")
        val conn = openHttp(peer, token, "/api/v1/mac/list?path=$enc", "GET", 8000)
        try {
            if (conn.responseCode >= 300) throw FileNotFoundException("HTTP ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val arr = json.getJSONArray("entries")
            val list = ArrayList<RemoteStat>(arr.length())
            for (i in 0 until arr.length()) {
                val st = parseStatObj(arr.getJSONObject(i))
                list.add(st)
                statCache[st.path] = CachedStat(st, now)
            }
            dirCache[rel] = CachedDir(list, now)
            return list
        } finally {
            conn.disconnect()
        }
    }

    private fun parseStatObj(obj: JSONObject): RemoteStat {
        val isDir = obj.getBoolean("isDir")
        return RemoteStat(
            name = obj.getString("name"),
            path = obj.optString("path", ""),
            isDir = isDir,
            size = obj.optLong("size", 0L),
            mtimeMs = obj.optLong("mtimeMs", System.currentTimeMillis()),
            mime = if (isDir) Document.MIME_TYPE_DIR else obj.optString("mime", "application/octet-stream")
        )
    }

    private fun downloadToLocalFile(peer: MacPeerInfo, token: String, rel: String, dest: File) {
        val enc = URLEncoder.encode(rel, "UTF-8")
        val conn = openHttp(peer, token, "/api/v1/mac/file?path=$enc", "GET", 30000)
        try {
            if (conn.responseCode >= 300) throw FileNotFoundException("HTTP ${conn.responseCode}")
            conn.inputStream.use { ins ->
                FileOutputStream(dest).use { fos -> ins.copyTo(fos, 64 * 1024) }
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun uploadLocalFile(peer: MacPeerInfo, token: String, rel: String, src: File) {
        val enc = URLEncoder.encode(rel, "UTF-8")
        val len = src.length()
        val conn = openHttp(peer, token, "/api/v1/mac/file?path=$enc&mtime=${src.lastModified()}", "PUT", 60000).apply {
            doOutput = true
            setFixedLengthStreamingMode(len)
        }
        try {
            src.inputStream().use { ins ->
                conn.outputStream.use { out -> ins.copyTo(out, 64 * 1024) }
            }
            if (conn.responseCode >= 300) throw FileNotFoundException("Upload HTTP ${conn.responseCode}")
        } finally {
            conn.disconnect()
        }
    }

    private fun addRow(cursor: MatrixCursor, item: RemoteStat) {
        val nested = item.path.contains('/')
        val flags = if (item.isDir) {
            Document.FLAG_DIR_SUPPORTS_CREATE or
                (if (nested) Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME else 0)
        } else {
            Document.FLAG_SUPPORTS_WRITE or
                (if (nested) Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME else 0)
        }
        cursor.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, docIdForPath(item.path))
            add(Document.COLUMN_DISPLAY_NAME, item.name)
            add(Document.COLUMN_MIME_TYPE, item.mime)
            add(Document.COLUMN_SIZE, item.size)
            add(Document.COLUMN_LAST_MODIFIED, item.mtimeMs)
            add(Document.COLUMN_FLAGS, flags)
        }
    }

    private fun invalidateCache(parentRel: String, rel: String) {
        dirCache.remove(parentRel)
        statCache.remove(rel)
    }

    private fun notifyParent(ctx: Context, parentDocId: String?) {
        val uri = DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocId ?: docIdForPath(""))
        ctx.contentResolver.notifyChange(uri, null)
    }

    private fun resolveRootProjection(projection: Array<out String>?): Array<out String> =
        projection ?: DEFAULT_ROOT_PROJECTION

    private fun resolveDocProjection(projection: Array<out String>?): Array<out String> =
        projection ?: DEFAULT_DOC_PROJECTION

    companion object {
        const val AUTHORITY = "com.algospider.airbridge.documents"
        const val ROOT_ID = "mac_root"

        fun docIdForPath(relPath: String): String = "mac:${relPath.trim('/')}"

        fun relPathFromDocId(docId: String?): String =
            (docId ?: "mac:").removePrefix("mac:").trim('/')

        fun notifyRootsChanged(context: Context) {
            try {
                context.contentResolver.notifyChange(DocumentsContract.buildRootsUri(AUTHORITY), null)
                context.contentResolver.notifyChange(
                    DocumentsContract.buildChildDocumentsUri(AUTHORITY, docIdForPath("")),
                    null
                )
            } catch (_: Throwable) {
            }
        }

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_MIME_TYPES,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_AVAILABLE_BYTES,
            Root.COLUMN_CAPACITY_BYTES,
            Root.COLUMN_QUERY_ARGS
        )

        private val DEFAULT_DOC_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_SIZE
        )
    }
}
