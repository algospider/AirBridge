package com.algospider.airbridge.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.algospider.airbridge.AirBridgeApp
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.MacEntry
import com.algospider.airbridge.config.MacOverview
import com.algospider.airbridge.continuity.ContinuityCameraActivity
import com.algospider.airbridge.continuity.ContinuityHub
import com.algospider.airbridge.net.MacApiClient
import com.algospider.airbridge.saf.MacDocumentsProvider
import com.algospider.airbridge.ui.components.GlassHeader
import com.algospider.airbridge.ui.components.GlassTabBar
import com.algospider.airbridge.ui.screens.BackupScreen
import com.algospider.airbridge.ui.screens.BridgeScreen
import com.algospider.airbridge.ui.screens.ContinuityScreen
import com.algospider.airbridge.ui.screens.MacFilesScreen
import com.algospider.airbridge.ui.theme.AtmosphericGlassBackdrop
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun AirBridgeDashboard(
    onGrantStorage: () -> Unit,
    onToggleServer: (Boolean) -> Unit,
    onStopAndQuit: () -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onToggleSkipNomedia: (Boolean) -> Unit,
    onToggleHideDropGallery: (Boolean) -> Unit,
    onOpenSystemFiles: () -> Unit,
    onPinMacDrive: () -> Unit,
    onRefreshStats: () -> Unit,
    onPickFileForMacUpload: ((Uri) -> Unit) -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onRequestAccessibilityControl: () -> Unit,
    onRequestRuntimeContinuityPerms: () -> Unit,
    onRequestDndPolicyAccess: () -> Unit,
    onOpenImeSettings: () -> Unit
) {
    val state by AirBridgeApp.state.collectAsState()
    val continuity by ContinuityHub.state.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showToken by remember { mutableStateOf(false) }
    var showPairPanel by remember { mutableStateOf(false) }
    var manualHost by remember(state.macPeer.host) { mutableStateOf(state.macPeer.host) }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingMsg by remember { mutableStateOf<String?>(null) }

    var macPath by remember { mutableStateOf("") }
    var macSort by remember { mutableStateOf("name") }
    var macEntries by remember { mutableStateOf<List<MacEntry>>(emptyList()) }
    var macOverview by remember { mutableStateOf<MacOverview?>(null) }
    var macBusy by remember { mutableStateOf(false) }
    var macError by remember { mutableStateOf<String?>(null) }

    fun loadMacDirectory(path: String, sort: String = macSort) {
        val peer = state.macPeer
        if (!peer.isConfigured) {
            macError = "Not connected to Mac yet"
            return
        }
        scope.launch {
            macBusy = true
            macError = null
            try {
                val res = withContext(Dispatchers.IO) {
                    MacApiClient.fetchInfo(peer, state.token) to MacApiClient.fetchList(peer, state.token, path, sort)
                }
                macOverview = res.first
                macEntries = res.second
                macPath = path
            } catch (t: Throwable) {
                macError = t.message ?: "Mac unreachable"
            } finally {
                macBusy = false
            }
        }
    }

    fun connectManualHost(hostInput: String) {
        scope.launch {
            pairingBusy = true
            pairingMsg = null
            val probe = withContext(Dispatchers.IO) { BridgeConfig.probeMacPeer(hostInput, token = state.token) }
            pairingBusy = false
            if (probe != null) {
                BridgeConfig.saveMacPeer(context, probe)
                AirBridgeApp.updateState { it.copy(macPeer = probe) }
                MacDocumentsProvider.notifyRootsChanged(context)
                pairingMsg = "Connected to ${probe.name} (${probe.host})"
                showPairPanel = false
                if (selectedTab == 2) loadMacDirectory(macPath)
            } else {
                pairingMsg = "No reachable Mac AirBridge or token mismatch at $hostInput:8788"
            }
        }
    }

    LaunchedEffect(selectedTab, state.macPeer.host) {
        if (selectedTab == 2 && state.macPeer.isConfigured) {
            loadMacDirectory(macPath, macSort)
        }
        if (selectedTab == 1 && state.macPeer.isConfigured) {
            ContinuityHub.pullMacClipboardAndTelemetry(context)
        }
    }

    AtmosphericGlassBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            GlassHeader(
                state = state,
                onRefresh = {
                    onRefreshStats()
                    ContinuityHub.refreshPermissions(context)
                    if (selectedTab == 2) loadMacDirectory(macPath, macSort)
                    if (selectedTab == 1) ContinuityHub.pullMacClipboardAndTelemetry(context)
                },
                onQuit = onStopAndQuit
            )

            GlassTabBar(
                tabs = listOf("Bridge", "Continuity", "Mac Files", "Storage"),
                selectedTab = selectedTab,
                onSelect = { selectedTab = it }
            )

            when (selectedTab) {
                0 -> BridgeScreen(
                    state = state,
                    permissions = continuity.permissions,
                    showToken = showToken,
                    showPairPanel = showPairPanel,
                    manualHost = manualHost,
                    pairingBusy = pairingBusy,
                    pairingMsg = pairingMsg,
                    onGrantStorage = onGrantStorage,
                    onToggleServer = onToggleServer,
                    onToggleShowToken = { showToken = !showToken },
                    onCopyToken = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("AirBridge", state.token))
                        Toast.makeText(context, "Token copied", Toast.LENGTH_SHORT).show()
                    },
                    onTogglePairPanel = { showPairPanel = !showPairPanel },
                    onManualHostChange = { manualHost = it },
                    onConnectManual = { connectManualHost(manualHost) },
                    onOpenSystemFiles = onOpenSystemFiles,
                    onToggleAutoStart = onToggleAutoStart,
                    onRequestNotificationAccess = onRequestNotificationAccess,
                    onRequestAccessibilityControl = onRequestAccessibilityControl,
                    onRequestRuntimeContinuityPerms = onRequestRuntimeContinuityPerms,
                    onRequestDndPolicyAccess = onRequestDndPolicyAccess,
                    onOpenImeSettings = onOpenImeSettings
                )

                1 -> ContinuityScreen(
                    state = state,
                    continuity = continuity,
                    onSyncClipToMac = {
                        val item = ContinuityHub.readAndPushCurrentClipboard(context, force = true)
                        Toast.makeText(
                            context,
                            if (item != null) "Clipboard sent to Mac" else "Phone clipboard is empty",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    onPullMacClip = {
                        ContinuityHub.pullMacClipboardAndTelemetry(context)
                        Toast.makeText(context, "Pulled latest clipboard from Mac", Toast.LENGTH_SHORT).show()
                    },
                    onOpenImeSettings = onOpenImeSettings,
                    onSendHandoff = { txt ->
                        ContinuityHub.pushHandoffToMac(context, txt, "From Galaxy S25")
                        Toast.makeText(context, "Sent to Mac", Toast.LENGTH_SHORT).show()
                    },
                    onAirDropFileToMac = {
                        val peer = state.macPeer
                        if (!peer.isConfigured) return@ContinuityScreen
                        onPickFileForMacUpload { uri ->
                            scope.launch {
                                try {
                                    val info = withContext(Dispatchers.IO) {
                                        MacApiClient.uploadUri(context, peer, state.token, uri, "Downloads/AirBridgeDrop")
                                    }
                                    Toast.makeText(context, "AirDropped ${info.first} to Mac", Toast.LENGTH_SHORT).show()
                                } catch (t: Throwable) {
                                    Toast.makeText(context, "AirDrop failed: ${t.message}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    },
                    onCaptureToMac = { mode ->
                        val i = Intent(context, ContinuityCameraActivity::class.java).putExtra("mode", mode)
                        context.startActivity(i)
                    },
                    onPingMac = {
                        ContinuityHub.pingMac(context)
                        Toast.makeText(context, "Ringing Mac...", Toast.LENGTH_SHORT).show()
                    }
                )

                2 -> MacFilesScreen(
                    state = state,
                    macPath = macPath,
                    macSort = macSort,
                    macEntries = macEntries,
                    macOverview = macOverview,
                    macBusy = macBusy,
                    macError = macError,
                    onNavigate = { p -> loadMacDirectory(p, macSort) },
                    onCycleSort = {
                        val next = when (macSort) {
                            "name" -> "mtime"
                            "mtime" -> "size"
                            else -> "name"
                        }
                        macSort = next
                        loadMacDirectory(macPath, next)
                    },
                    onOpenSystemFiles = onOpenSystemFiles,
                    onPinMacDrive = onPinMacDrive,
                    onUpload = {
                        val peer = state.macPeer
                        if (!peer.isConfigured) return@MacFilesScreen
                        onPickFileForMacUpload { uri ->
                            scope.launch {
                                macBusy = true
                                try {
                                    val info = withContext(Dispatchers.IO) {
                                        MacApiClient.uploadUri(context, peer, state.token, uri, macPath)
                                    }
                                    Toast.makeText(context, "Sent ${info.first}", Toast.LENGTH_SHORT).show()
                                    loadMacDirectory(macPath, macSort)
                                } catch (t: Throwable) {
                                    Toast.makeText(context, "Upload failed: ${t.message}", Toast.LENGTH_SHORT).show()
                                } finally {
                                    macBusy = false
                                }
                            }
                        }
                    },
                    onDownloadFile = { entry ->
                        scope.launch {
                            macBusy = true
                            try {
                                val saved = withContext(Dispatchers.IO) {
                                    MacApiClient.downloadFile(context, state.macPeer, state.token, entry)
                                }
                                Toast.makeText(context, "Saved to /AirBridgeDrop/${saved.name}", Toast.LENGTH_SHORT).show()
                            } catch (t: Throwable) {
                                Toast.makeText(context, "Download failed: ${t.message}", Toast.LENGTH_SHORT).show()
                            } finally {
                                macBusy = false
                            }
                        }
                    },
                    onRetry = { loadMacDirectory(macPath, macSort) },
                    onOpenPairHelp = {
                        selectedTab = 0
                        showPairPanel = true
                    }
                )

                else -> BackupScreen(
                    state = state,
                    onToggleSkipNomedia = onToggleSkipNomedia,
                    onToggleHideDropGallery = onToggleHideDropGallery,
                    onTidyClutter = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                val root = BridgeConfig.getRootDir()
                                val trash = File(root, "AirBridgeTrash/root-xml-dumps")
                                trash.mkdirs()
                                root.listFiles()?.forEach { f ->
                                    if (f.isFile && f.name.endsWith(".xml", ignoreCase = true)) {
                                        f.renameTo(File(trash, f.name))
                                    }
                                }
                            }
                            onRefreshStats()
                        }
                    }
                )
            }
        }
    }
}
