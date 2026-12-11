package com.algospider.airbridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.algospider.airbridge.config.BridgeConfig

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (BridgeConfig.isAutoStart(context) && BridgeConfig.wasRunning(context) && BridgeConfig.hasStoragePermission()) {
            try {
                BridgeService.start(context)
            } catch (_: Throwable) {
            }
        }
    }
}
