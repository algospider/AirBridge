package com.algospider.airbridge

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.MacPeerInfo
import com.algospider.airbridge.continuity.CallBridge
import com.algospider.airbridge.continuity.ClipboardRelayActivity
import com.algospider.airbridge.continuity.ContinuityHub
import com.algospider.airbridge.continuity.RingAlarmActivity
import com.algospider.airbridge.continuity.S25MediaService
import com.algospider.airbridge.continuity.S25ScreenService
import com.algospider.airbridge.continuity.SmsBridge
import com.algospider.airbridge.net.BridgeServer
import com.algospider.airbridge.saf.MacDocumentsProvider
import android.content.Intent
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class BridgeService : Service() {

    private var server: BridgeServer? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var macDiscoveryListener: NsdManager.DiscoveryListener? = null
    private val pendingMacResolves = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val resolvingMac = AtomicBoolean(false)
    private val bgExecutor = Executors.newSingleThreadExecutor()
    private var smsObserver: ContentObserver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_STOP_AND_QUIT -> {
                val quitApp = intent.action == ACTION_STOP_AND_QUIT
                BridgeConfig.setWasRunning(this, false)
                S25MediaService.stopAll(this)
                S25ScreenService.stop(this)
                RingAlarmActivity.stopRing(this)
                teardownBridgeResources(clearAllNotifications = quitApp)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                if (quitApp) {
                    AirBridgeApp.finishAllActivities()
                }
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                refreshTelemetry()
                return START_STICKY
            }
        }

        startBridge()
        return START_STICKY
    }

    private fun startBridge() {
        val port = BridgeConfig.getPort(this)
        val token = BridgeConfig.getOrCreateToken(this)
        val ip = BridgeConfig.getWifiIpAddress(this)

        val notif = buildNotification(ip, port)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        if (server == null) {
            try {
                val srv = BridgeServer(applicationContext, port, token)
                srv.start()
                server = srv
                acquireWifiLock()
                registerMdns(port)
                registerContinuityWatchers()
                BridgeConfig.setWasRunning(this, true)
                AirBridgeApp.updateState {
                    it.copy(
                        running = true,
                        port = port,
                        ipAddress = ip,
                        token = token,
                        hasAllFilesAccess = BridgeConfig.hasStoragePermission(),
                        lastError = null
                    )
                }
            } catch (t: Throwable) {
                AirBridgeApp.updateState {
                    it.copy(running = false, lastError = t.message ?: "Server failed")
                }
                stopSelf()
                return
            }
        } else {
            AirBridgeApp.updateState {
                it.copy(
                    running = true,
                    ipAddress = ip,
                    hasAllFilesAccess = BridgeConfig.hasStoragePermission()
                )
            }
        }

        refreshTelemetry()
        AirBridgeWidgetProvider.refreshAll(this)
        BridgeTileService.requestTileUpdate(this)
        broadcastStatus(true, ip, port)
    }

    private fun broadcastStatus(running: Boolean, ip: String, port: Int) {
        try {
            val stats = AirBridgeApp.state.value.storage
            val intent = Intent("com.algospider.airbridge.STATUS_CHANGED").apply {
                putExtra("running", running)
                putExtra("ip", ip)
                putExtra("port", port)
                putExtra("freeBytes", stats.freeBytes)
            }
            sendBroadcast(intent)
        } catch (_: Throwable) {
        }
    }

    fun refreshTelemetry() {
        bgExecutor.execute {
            val stats = BridgeConfig.collectStorageStats()
            val ip = BridgeConfig.getWifiIpAddress(this)
            AirBridgeApp.updateState {
                it.copy(
                    ipAddress = ip,
                    hasAllFilesAccess = BridgeConfig.hasStoragePermission(),
                    storage = stats
                )
            }
            AirBridgeWidgetProvider.refreshAll(this)
        }
    }

    private fun acquireWifiLock() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "AirBridge:WifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {
        }
    }

    private fun registerMdns(port: Int) {
        try {
            val mgr = getSystemService(Context.NSD_SERVICE) as NsdManager
            nsdManager = mgr
            val info = NsdServiceInfo().apply {
                serviceName = "AirBridge-${Build.MODEL.replace(" ", "-")}"
                serviceType = "_airbridge._tcp."
                setPort(port)
                setAttribute("model", Build.MODEL)
                setAttribute("ver", "1")
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            registrationListener = listener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)

            val disc = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.serviceType.contains("_airbridge-mac._tcp")) {
                        pendingMacResolves.add(serviceInfo)
                        drainMacResolveQueue(mgr)
                    }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            macDiscoveryListener = disc
            mgr.discoverServices("_airbridge-mac._tcp.", NsdManager.PROTOCOL_DNS_SD, disc)
        } catch (_: Throwable) {
        }
    }

    private fun drainMacResolveQueue(mgr: NsdManager) {
        if (!resolvingMac.compareAndSet(false, true)) return
        val next = pendingMacResolves.poll()
        if (next == null) {
            resolvingMac.set(false)
            return
        }
        try {
            @Suppress("DEPRECATION")
            mgr.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                    resolvingMac.set(false)
                    drainMacResolveQueue(mgr)
                }

                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    val hostAddr = resolved.host?.hostAddress
                    if (!hostAddr.isNullOrBlank()) {
                        val peer = MacPeerInfo(
                            host = hostAddr,
                            port = resolved.port,
                            name = resolved.serviceName.ifBlank { "Mac" },
                            shareRoot = BridgeConfig.getMacPeer(this@BridgeService).shareRoot
                        )
                        BridgeConfig.saveMacPeer(this@BridgeService, peer)
                        AirBridgeApp.updateState { it.copy(macPeer = peer) }
                        MacDocumentsProvider.notifyRootsChanged(this@BridgeService)
                        ContinuityHub.pullMacClipboardAndTelemetry(this@BridgeService)
                        ContinuityHub.pushPhoneTelemetry(this@BridgeService)
                    }
                    resolvingMac.set(false)
                    drainMacResolveQueue(mgr)
                }
            })
        } catch (_: Throwable) {
            resolvingMac.set(false)
        }
    }

    private fun buildNotification(ip: String, port: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseIntent = PendingIntent.getService(
            this,
            4,
            Intent(this, BridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val quitIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, BridgeService::class.java).setAction(ACTION_STOP_AND_QUIT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val clipIntent = PendingIntent.getActivity(
            this,
            3,
            Intent(this, ClipboardRelayActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, AirBridgeApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bridge_tile)
            .setContentTitle("AirBridge Continuity Live")
            .setContentText("$ip:$port · Storage, Clipboard, Notifications & Calls ready")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Sync Clip", clipIntent)
            .addAction(0, "Stop", pauseIntent)
            .addAction(0, "Quit", quitIntent)
            .build()
    }

    private fun registerContinuityWatchers() {
        ContinuityHub.refreshPermissions(this)
        CallBridge.registerCallListener(this)
        if (smsObserver == null && SmsBridge.hasSmsRead(this)) {
            try {
                val obs = SmsBridge.createSmsObserver(this)
                contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, obs)
                smsObserver = obs
            } catch (_: Throwable) {
            }
        }
        ContinuityHub.pullMacClipboardAndTelemetry(this)
        ContinuityHub.pushPhoneTelemetry(this)
    }

    private fun teardownBridgeResources(clearAllNotifications: Boolean = false) {
        smsObserver?.let {
            try {
                contentResolver.unregisterContentObserver(it)
            } catch (_: Throwable) {
            }
        }
        smsObserver = null
        CallBridge.unregisterCallListener(this)
        server?.stop()
        server = null
        try {
            registrationListener?.let { nsdManager?.unregisterService(it) }
        } catch (_: Throwable) {
        }
        try {
            macDiscoveryListener?.let { nsdManager?.stopServiceDiscovery(it) }
        } catch (_: Throwable) {
        }
        registrationListener = null
        macDiscoveryListener = null
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Throwable) {
        }
        wifiLock = null
        bgExecutor.shutdownNow()
        try {
            val nm = getSystemService(NotificationManager::class.java)
            if (clearAllNotifications) nm?.cancelAll() else nm?.cancel(NOTIF_ID)
        } catch (_: Throwable) {
        }
        AirBridgeApp.updateState { it.copy(running = false, activeClients = 0) }
        AirBridgeWidgetProvider.refreshAll(this)
        BridgeTileService.requestTileUpdate(this)
        broadcastStatus(false, BridgeConfig.getWifiIpAddress(this), BridgeConfig.getPort(this))
    }

    override fun onDestroy() {
        S25MediaService.stopAll(this)
        S25ScreenService.stop(this)
        RingAlarmActivity.stopRing(this)
        teardownBridgeResources(clearAllNotifications = false)
        super.onDestroy()
    }

    companion object {
        private const val NOTIF_ID = 8787
        const val ACTION_START = "com.algospider.airbridge.ACTION_START"
        const val ACTION_STOP = "com.algospider.airbridge.ACTION_STOP"
        const val ACTION_STOP_AND_QUIT = "com.algospider.airbridge.ACTION_STOP_AND_QUIT"
        const val ACTION_FINISH_ACTIVITY = "com.algospider.airbridge.ACTION_FINISH_ACTIVITY"
        const val ACTION_REFRESH = "com.algospider.airbridge.ACTION_REFRESH"

        fun start(context: Context) {
            val intent = Intent(context, BridgeService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            BridgeConfig.setWasRunning(context, false)
            S25MediaService.stopAll(context)
            S25ScreenService.stop(context)
            RingAlarmActivity.stopRing(context)
            try {
                context.stopService(Intent(context, BridgeService::class.java))
            } catch (_: Throwable) {
            }
            try {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
            } catch (_: Throwable) {
            }
            AirBridgeApp.updateState { it.copy(running = false, activeClients = 0) }
            AirBridgeWidgetProvider.refreshAll(context)
            BridgeTileService.requestTileUpdate(context)
        }

        fun stopAndQuit(context: Context) {
            stop(context)
            try {
                context.getSystemService(NotificationManager::class.java)?.cancelAll()
            } catch (_: Throwable) {
            }
            AirBridgeApp.finishAllActivities()
        }
    }
}
