package com.algospider.airbridge

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.algospider.airbridge.config.BridgeConfig

class AirBridgeWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) {
            updateWidget(context, appWidgetManager, id)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_WIDGET_TOGGLE -> {
                if (AirBridgeApp.state.value.running) {
                    BridgeService.stop(context)
                } else {
                    BridgeService.start(context)
                }
            }
            ACTION_WIDGET_REFRESH -> refreshAll(context)
        }
    }

    companion object {
        const val ACTION_WIDGET_TOGGLE = "com.algospider.airbridge.ACTION_WIDGET_TOGGLE"
        const val ACTION_WIDGET_REFRESH = "com.algospider.airbridge.ACTION_WIDGET_REFRESH"

        fun refreshAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, AirBridgeWidgetProvider::class.java))
            for (id in ids) {
                updateWidget(context, mgr, id)
            }
        }

        private fun updateWidget(context: Context, mgr: AppWidgetManager, widgetId: Int) {
            val views = RemoteViews(context.packageName, R.layout.widget_airbridge)
            val state = AirBridgeApp.state.value
            val ip = BridgeConfig.getWifiIpAddress(context)
            val stats = if (state.storage.totalBytes > 0L) state.storage else BridgeConfig.collectStorageStats()
            val freeStr = BridgeConfig.formatBytes(stats.freeBytes)

            if (state.running) {
                views.setTextViewText(R.id.widget_title, "AirBridge · Mac Sync Live")
                views.setTextViewText(R.id.widget_subtitle, "$ip:${state.port} · $freeStr free")
                views.setTextViewText(R.id.widget_toggle_btn, "LIVE")
                views.setInt(R.id.widget_toggle_btn, "setBackgroundResource", R.drawable.widget_pill_active)
            } else {
                views.setTextViewText(R.id.widget_title, "AirBridge · Wi-Fi Sync")
                views.setTextViewText(R.id.widget_subtitle, "Paused · $freeStr free on phone")
                views.setTextViewText(R.id.widget_toggle_btn, "START")
                views.setInt(R.id.widget_toggle_btn, "setBackgroundResource", R.drawable.widget_pill_muted)
            }

            val openPi = PendingIntent.getActivity(
                context,
                10,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPi)

            val togglePi = PendingIntent.getBroadcast(
                context,
                11,
                Intent(context, AirBridgeWidgetProvider::class.java).setAction(ACTION_WIDGET_TOGGLE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_toggle_btn, togglePi)

            mgr.updateAppWidget(widgetId, views)
        }
    }
}
