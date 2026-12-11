package com.algospider.airbridge

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.BridgeState
import com.algospider.airbridge.config.TransferEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

class AirBridgeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        val token = BridgeConfig.getOrCreateToken(this)
        _state.update {
            it.copy(
                token = token,
                port = BridgeConfig.getPort(this),
                autoStart = BridgeConfig.isAutoStart(this),
                skipNomedia = BridgeConfig.isSkipNomedia(this),
                hideDropFromGallery = BridgeConfig.isDropHiddenFromGallery(this),
                hasAllFilesAccess = BridgeConfig.hasStoragePermission(),
                ipAddress = BridgeConfig.getWifiIpAddress(this),
                macPeer = BridgeConfig.getMacPeer(this)
            )
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "AirBridge Wireless Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps wireless Finder mount and Mac sync active over Wi-Fi."
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "airbridge_sync_channel"
        lateinit var instance: AirBridgeApp
            private set

        private val eventSeq = AtomicLong(1L)
        private val _state = MutableStateFlow(BridgeState())
        val state: StateFlow<BridgeState> = _state.asStateFlow()

        fun updateState(transform: (BridgeState) -> BridgeState) {
            _state.update(transform)
        }

        fun recordTransfer(path: String, direction: String, bytes: Long) {
            val evt = TransferEvent(
                id = eventSeq.getAndIncrement(),
                path = path,
                direction = direction,
                bytes = bytes,
                timestampMs = System.currentTimeMillis()
            )
            _state.update { cur ->
                val nextIn = cur.bytesIn + if (direction == "UP") bytes else 0L
                val nextOut = cur.bytesOut + if (direction == "DOWN") bytes else 0L
                cur.copy(
                    bytesIn = nextIn,
                    bytesOut = nextOut,
                    recentEvents = (listOf(evt) + cur.recentEvents).take(30)
                )
            }
        }
    }
}
