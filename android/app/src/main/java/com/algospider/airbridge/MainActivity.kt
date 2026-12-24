package com.algospider.airbridge

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.core.content.ContextCompat
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.continuity.ContinuityHub
import com.algospider.airbridge.saf.MacDocumentsProvider
import com.algospider.airbridge.ui.AirBridgeDashboard
import com.algospider.airbridge.ui.theme.AirGlassTokens

class MainActivity : ComponentActivity() {

    private var onUploadUriReady: ((Uri) -> Unit)? = null
    private var pausedInSession = false

    private val notifLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val continuityPermsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        ContinuityHub.refreshPermissions(this)
    }

    private val docPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onUploadUriReady?.invoke(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        refreshAndMaybeStart(forceAutoConnect = true)
        if (intent?.action == ACTION_OPEN_MAC_DRIVE) {
            openMacInSystemFiles()
        }

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = AirGlassTokens.Accent,
                    onPrimary = AirGlassTokens.AccentOnFill,
                    background = AirGlassTokens.CanvasObsidian,
                    surface = AirGlassTokens.CanvasObsidian,
                    surfaceContainerLow = AirGlassTokens.GlassFillSubtle,
                    surfaceContainerHigh = AirGlassTokens.GlassFillElevated,
                    onSurface = AirGlassTokens.TextPrimary,
                    onSurfaceVariant = AirGlassTokens.TextSecondary,
                    outline = AirGlassTokens.Hairline
                )
            ) {
                AirBridgeDashboard(
                    onGrantStorage = { openStoragePermission() },
                    onToggleServer = { shouldRun ->
                        pausedInSession = !shouldRun
                        if (shouldRun) {
                            BridgeService.start(this)
                        } else {
                            BridgeService.stop(this)
                            Toast.makeText(this, "AirBridge service stopped (0% battery)", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onStopAndQuit = {
                        pausedInSession = true
                        BridgeService.stopAndQuit(this)
                    },
                    onToggleAutoStart = { enabled ->
                        BridgeConfig.setAutoStart(this, enabled)
                        AirBridgeApp.updateState { it.copy(autoStart = enabled) }
                    },
                    onToggleSkipNomedia = { enabled ->
                        BridgeConfig.setSkipNomedia(this, enabled)
                        AirBridgeApp.updateState { it.copy(skipNomedia = enabled) }
                    },
                    onToggleHideDropGallery = { hide ->
                        BridgeConfig.setDropHiddenFromGallery(this, hide)
                        AirBridgeApp.updateState { it.copy(hideDropFromGallery = hide) }
                    },
                    onOpenSystemFiles = { openMacInSystemFiles() },
                    onPinMacDrive = { pinMacDriveShortcut() },
                    onRefreshStats = { refreshStorageStatsAsync() },
                    onPickFileForMacUpload = { callback ->
                        onUploadUriReady = callback
                        docPickerLauncher.launch(arrayOf("*/*"))
                    },
                    onRequestNotificationAccess = {
                        try {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        } catch (_: Throwable) {
                        }
                    },
                    onRequestAccessibilityControl = {
                        try {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            Toast.makeText(
                                this,
                                "Enable AirBridge Touch Control in Installed apps (if blocked on Samsung, allow Restricted settings in App Info)",
                                Toast.LENGTH_LONG
                            ).show()
                        } catch (_: Throwable) {
                        }
                    },
                    onRequestRuntimeContinuityPerms = {
                        continuityPermsLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_SMS,
                                Manifest.permission.SEND_SMS,
                                Manifest.permission.RECEIVE_SMS,
                                Manifest.permission.READ_CONTACTS,
                                Manifest.permission.READ_PHONE_STATE,
                                Manifest.permission.READ_CALL_LOG,
                                Manifest.permission.CALL_PHONE,
                                Manifest.permission.ANSWER_PHONE_CALLS,
                                Manifest.permission.CAMERA,
                                Manifest.permission.RECORD_AUDIO
                            )
                        )
                    },
                    onRequestDndPolicyAccess = {
                        try {
                            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                        } catch (_: Throwable) {
                        }
                    },
                    onOpenImeSettings = {
                        try {
                            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                        } catch (_: Throwable) {
                        }
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pausedInSession = false
        refreshAndMaybeStart(forceAutoConnect = true)
        if (intent.action == ACTION_OPEN_MAC_DRIVE) {
            openMacInSystemFiles()
        }
    }

    override fun onResume() {
        super.onResume()
        ContinuityHub.refreshPermissions(this)
        refreshAndMaybeStart(forceAutoConnect = false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            ContinuityHub.refreshPermissions(this)
            ContinuityHub.readAndPushCurrentClipboard(this, force = false)
        }
    }

    private fun refreshAndMaybeStart(forceAutoConnect: Boolean = false) {
        val hasPerm = BridgeConfig.hasStoragePermission()
        AirBridgeApp.updateState {
            it.copy(
                hasAllFilesAccess = hasPerm,
                ipAddress = BridgeConfig.getWifiIpAddress(this),
                token = BridgeConfig.getOrCreateToken(this),
                macPeer = BridgeConfig.getMacPeer(this),
                skipNomedia = BridgeConfig.isSkipNomedia(this),
                hideDropFromGallery = BridgeConfig.isDropHiddenFromGallery(this)
            )
        }
        if (hasPerm && !AirBridgeApp.state.value.running &&
            (BridgeConfig.wasRunning(this) || (forceAutoConnect && !pausedInSession))
        ) {
            BridgeService.start(this)
        } else {
            refreshStorageStatsAsync()
        }
    }

    private fun refreshStorageStatsAsync() {
        Thread {
            val stats = BridgeConfig.collectStorageStats(forceRefresh = true)
            val ip = BridgeConfig.getWifiIpAddress(this)
            AirBridgeApp.updateState {
                it.copy(
                    ipAddress = ip,
                    hasAllFilesAccess = BridgeConfig.hasStoragePermission(),
                    storage = stats
                )
            }
            AirBridgeWidgetProvider.refreshAll(this)
        }.start()
    }

    private fun openMacInSystemFiles() {
        val rootUri = DocumentsContract.buildRootUri(MacDocumentsProvider.AUTHORITY, MacDocumentsProvider.ROOT_ID)
        val candidates = listOf(
            Intent(Intent.ACTION_VIEW, rootUri).apply {
                setPackage("com.google.android.documentsui")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_VIEW, rootUri).apply {
                setPackage("com.android.documentsui")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_VIEW, rootUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: Throwable) {
            }
        }
        Toast.makeText(this, "Open System Files -> Browse -> Mac · ${AirBridgeApp.state.value.macPeer.name}", Toast.LENGTH_LONG).show()
    }

    private fun pinMacDriveShortcut() {
        val sm = getSystemService(ShortcutManager::class.java) ?: return
        if (!sm.isRequestPinShortcutSupported) {
            Toast.makeText(this, "Long-press AirBridge icon -> Mac Drive", Toast.LENGTH_SHORT).show()
            return
        }
        val info = ShortcutInfo.Builder(this, "mac_drive_pinned")
            .setShortLabel(getString(R.string.shortcut_mac_drive_short))
            .setLongLabel(getString(R.string.shortcut_mac_drive_long))
            .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(
                Intent(ACTION_OPEN_MAC_DRIVE)
                    .setClassName(packageName, MainActivity::class.java.name)
            )
            .build()
        sm.requestPinShortcut(info, null)
    }

    companion object {
        const val ACTION_OPEN_MAC_DRIVE = "com.algospider.airbridge.OPEN_MAC_DRIVE"
    }

    private fun openStoragePermission() {
        try {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Throwable) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }
}
