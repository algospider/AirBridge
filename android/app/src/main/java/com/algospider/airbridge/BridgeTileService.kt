package com.algospider.airbridge

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.algospider.airbridge.config.BridgeConfig

class BridgeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val isRunning = AirBridgeApp.state.value.running
        if (isRunning) {
            BridgeService.stop(this)
        } else {
            BridgeService.start(this)
        }
        syncTile(!isRunning)
    }

    private fun syncTile(forceState: Boolean? = null) {
        val tile = qsTile ?: return
        val state = AirBridgeApp.state.value
        val active = forceState ?: state.running
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "AirBridge"
        tile.subtitle = if (active) "${BridgeConfig.getWifiIpAddress(this)}:${state.port}" else "Tap to start"
        tile.updateTile()
    }

    companion object {
        fun requestTileUpdate(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, BridgeTileService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}
