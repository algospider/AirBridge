package com.algospider.airbridge.config

data class TransferEvent(
    val id: Long,
    val path: String,
    val direction: String, // "UP", "DOWN", "DAV", "DEL"
    val bytes: Long,
    val timestampMs: Long
)

data class StorageStats(
    val totalBytes: Long = 0L,
    val freeBytes: Long = 0L,
    val usedBytes: Long = 0L,
    val dcimBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val documentsBytes: Long = 0L,
    val picturesBytes: Long = 0L,
    val clutterFiles: List<Pair<String, Long>> = emptyList()
)

data class MacPeerInfo(
    val host: String = "",
    val port: Int = 8788,
    val mediaPort: Int = 8789,
    val name: String = "Mac",
    val shareRoot: String = ""
) {
    val isConfigured: Boolean get() = host.isNotBlank()
}

data class MacEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val size: Long,
    val mtimeMs: Long = 0L
)

data class MacOverview(
    val name: String = "Mac",
    val platform: String = "macOS",
    val freeBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val shortcuts: List<String> = listOf("Desktop", "Downloads", "Documents", "Pictures", "PhoneSync")
)

data class BridgeState(
    val running: Boolean = false,
    val port: Int = 8787,
    val ipAddress: String = "0.0.0.0",
    val token: String = "",
    val autoStart: Boolean = false,
    val skipNomedia: Boolean = true,
    val hideDropFromGallery: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val activeClients: Int = 0,
    val bytesIn: Long = 0L,
    val bytesOut: Long = 0L,
    val recentEvents: List<TransferEvent> = emptyList(),
    val storage: StorageStats = StorageStats(),
    val macPeer: MacPeerInfo = MacPeerInfo(),
    val lastError: String? = null
)
