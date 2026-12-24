package com.algospider.airbridge.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ScreenShare
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.FlipCameraAndroid
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.BridgeState
import com.algospider.airbridge.continuity.ContinuityHub
import com.algospider.airbridge.continuity.ContinuityUiState
import com.algospider.airbridge.continuity.MacCameraActivity
import com.algospider.airbridge.continuity.MacRemoteDisplayActivity
import com.algospider.airbridge.continuity.S25MediaService
import com.algospider.airbridge.continuity.S25ScreenService
import com.algospider.airbridge.ui.components.GlassActionPill
import com.algospider.airbridge.ui.components.GlassHairline
import com.algospider.airbridge.ui.components.GlassPanel
import com.algospider.airbridge.ui.components.SectionTitle
import com.algospider.airbridge.ui.theme.AirGlassTokens
import com.algospider.airbridge.ui.theme.frostedGlass

@Composable
fun ContinuityScreen(
    state: BridgeState,
    continuity: ContinuityUiState,
    onSyncClipToMac: () -> Unit,
    onPullMacClip: () -> Unit,
    onOpenImeSettings: () -> Unit,
    onSendHandoff: (String) -> Unit,
    onAirDropFileToMac: () -> Unit,
    onCaptureToMac: (String) -> Unit,
    onPingMac: () -> Unit
) {
    val context = LocalContext.current
    var handoffInput by remember { mutableStateOf("") }
    var noteDraft by remember(continuity.sharedNote) { mutableStateOf(continuity.sharedNote) }
    val macReady = state.macPeer.isConfigured

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!macReady) {
                    GlassPanel(cornerRadius = 16.dp, fill = AirGlassTokens.GlassFillSubtle) {
                        Text(
                            "Connect your Mac on the Bridge tab to unlock display mirroring, camera & mic sharing, and remote controls.",
                            color = AirGlassTokens.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }

                // Cross-Device Display, Camera & Microphone
                GlassPanel(cornerRadius = 18.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Display, Camera & Mic Bridge", color = AirGlassTokens.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    "Mirror or extend Mac onto S25 with touch, or share S25 camera & mic to Mac",
                                    color = AirGlassTokens.TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                            if (continuity.s25CameraStreaming || continuity.s25MicStreaming || continuity.macMicListening || continuity.s25ScreenStreaming) {
                                GlassActionPill(
                                    label = "Stop Live",
                                    primary = false,
                                    icon = Icons.Rounded.StopCircle,
                                    onClick = {
                                        S25MediaService.stopAll(context)
                                        S25ScreenService.stop(context)
                                    }
                                )
                            }
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.CastConnected,
                                label = "Mirror Mac",
                                enabled = macReady,
                                onClick = {
                                    context.startActivity(Intent(context, MacRemoteDisplayActivity::class.java).putExtra("mode", "mirror"))
                                }
                            )
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.DesktopWindows,
                                label = "Extend Mac (2nd)",
                                enabled = macReady,
                                onClick = {
                                    context.startActivity(Intent(context, MacRemoteDisplayActivity::class.java).putExtra("mode", "extend"))
                                }
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.Videocam,
                                label = "View Mac Cam",
                                enabled = macReady,
                                onClick = {
                                    context.startActivity(Intent(context, MacCameraActivity::class.java))
                                }
                            )
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.Mic,
                                label = if (continuity.macMicListening) "Mac Mic: ON" else "Listen Mac Mic",
                                enabled = macReady,
                                active = continuity.macMicListening,
                                onClick = {
                                    S25MediaService.toggleMacMic(context, !continuity.macMicListening)
                                }
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.CameraAlt,
                                label = if (continuity.s25CameraStreaming) "S25 Cam: LIVE" else "Share S25 Cam",
                                enabled = macReady && continuity.permissions.cameraAccess,
                                active = continuity.s25CameraStreaming,
                                onClick = {
                                    S25MediaService.updateStreams(
                                        context,
                                        camera = !continuity.s25CameraStreaming,
                                        mic = continuity.s25MicStreaming,
                                        facing = continuity.s25CameraFacing,
                                        torch = continuity.s25Torch,
                                        zoom = continuity.s25Zoom
                                    )
                                }
                            )
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.Mic,
                                label = if (continuity.s25MicStreaming) "S25 Mic: LIVE" else "Share S25 Mic",
                                enabled = macReady && continuity.permissions.micAccess,
                                active = continuity.s25MicStreaming,
                                onClick = {
                                    S25MediaService.updateStreams(
                                        context,
                                        camera = continuity.s25CameraStreaming,
                                        mic = !continuity.s25MicStreaming,
                                        facing = continuity.s25CameraFacing,
                                        torch = continuity.s25Torch,
                                        zoom = continuity.s25Zoom
                                    )
                                }
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.FlipCameraAndroid,
                                label = "Flip (${continuity.s25CameraFacing})",
                                enabled = macReady && continuity.permissions.cameraAccess,
                                onClick = {
                                    val nextFacing = if (continuity.s25CameraFacing == "back") "front" else "back"
                                    S25MediaService.updateStreams(
                                        context,
                                        camera = true,
                                        mic = continuity.s25MicStreaming,
                                        facing = nextFacing,
                                        torch = false,
                                        zoom = continuity.s25Zoom
                                    )
                                }
                            )
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.ZoomIn,
                                label = "Zoom ${continuity.s25Zoom.toInt()}x",
                                enabled = macReady && continuity.s25CameraStreaming,
                                active = continuity.s25CameraStreaming && continuity.s25Zoom > 1.05f,
                                onClick = {
                                    val nextZoom = if (continuity.s25Zoom >= 3.0f) 1.0f else continuity.s25Zoom + 1.0f
                                    S25MediaService.updateStreams(
                                        context,
                                        camera = true,
                                        mic = continuity.s25MicStreaming,
                                        facing = continuity.s25CameraFacing,
                                        torch = continuity.s25Torch,
                                        zoom = nextZoom
                                    )
                                }
                            )
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.FlashlightOn.takeIf { continuity.s25Torch } ?: Icons.Rounded.FlashlightOff,
                                label = if (continuity.s25Torch) "Flash On" else "Flash",
                                enabled = macReady && continuity.s25CameraStreaming && continuity.s25CameraFacing == "back",
                                active = continuity.s25Torch,
                                onClick = {
                                    S25MediaService.updateStreams(
                                        context,
                                        camera = true,
                                        mic = continuity.s25MicStreaming,
                                        facing = continuity.s25CameraFacing,
                                        torch = !continuity.s25Torch,
                                        zoom = continuity.s25Zoom
                                    )
                                }
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(
                                modifier = Modifier.weight(1f),
                                icon = Icons.AutoMirrored.Rounded.ScreenShare,
                                label = if (continuity.s25ScreenStreaming) "S25 Screen: LIVE" else "Share S25 Screen (No USB)",
                                enabled = macReady,
                                active = continuity.s25ScreenStreaming,
                                onClick = {
                                    if (continuity.s25ScreenStreaming) {
                                        S25ScreenService.stop(context)
                                    } else {
                                        S25ScreenService.promptStart(context)
                                    }
                                }
                            )
                        }
                    }
                }

                // Control Mac Remote Deck
                GlassPanel(cornerRadius = 18.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Control ${state.macPeer.name.ifBlank { "Mac" }}", color = AirGlassTokens.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(Modifier.weight(1f), Icons.Rounded.SkipPrevious, "Prev", macReady) {
                                ContinuityHub.sendMacRemoteCommand(context, "previous")
                            }
                            ContinuityMiniAction(Modifier.weight(1f), Icons.Rounded.PlayArrow, "Play", macReady) {
                                ContinuityHub.sendMacRemoteCommand(context, "play_pause")
                            }
                            ContinuityMiniAction(Modifier.weight(1f), Icons.Rounded.SkipNext, "Next", macReady) {
                                ContinuityHub.sendMacRemoteCommand(context, "next")
                            }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(Modifier.weight(1f), Icons.AutoMirrored.Rounded.VolumeOff, "Mute", macReady) {
                                ContinuityHub.sendMacRemoteCommand(context, "mute")
                            }
                            ContinuityMiniAction(Modifier.weight(1f), Icons.AutoMirrored.Rounded.VolumeDown, "Vol -", macReady) {
                                ContinuityHub.sendMacRemoteCommand(context, "vol_down")
                            }
                            ContinuityMiniAction(Modifier.weight(1f), Icons.AutoMirrored.Rounded.VolumeUp, "Vol +", macReady) {
                                ContinuityHub.sendMacRemoteCommand(context, "vol_up")
                            }
                            ContinuityMiniAction(Modifier.weight(1f), Icons.Rounded.Lock, "Lock", macReady) {
                                ContinuityHub.sendMacRemoteCommand(context, "lock")
                            }
                        }
                    }
                }

                // Universal Clipboard Card
                GlassPanel(cornerRadius = 18.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Universal Clipboard", color = AirGlassTokens.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    text = continuity.latestClipboard?.let {
                                        "Latest from ${it.origin.uppercase()} · ${if (it.kind == "image") "Image" else "Text"}"
                                    } ?: "Copy text or images on Mac or S25",
                                    color = AirGlassTokens.TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                            if (!continuity.permissions.clipboardImeEnabled) {
                                GlassActionPill("IME Sync", primary = false, icon = Icons.Rounded.Keyboard, onClick = onOpenImeSettings)
                            }
                        }

                        val latest = continuity.latestClipboard
                        if (latest != null) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0x55060A0F), RoundedCornerShape(12.dp))
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = if (latest.kind == "image") "[Image · ${latest.mime}]" else latest.text,
                                    color = AirGlassTokens.TextPrimary,
                                    fontSize = 13.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            GlassActionPill("Send S25 Clip", primary = true, enabled = macReady, icon = Icons.Rounded.ContentCopy, onClick = onSyncClipToMac)
                            GlassActionPill("Pull Mac Clip", primary = false, enabled = macReady, icon = Icons.Rounded.ContentPaste, onClick = onPullMacClip)
                        }
                    }
                }

                // Shared Notes Continuity
                GlassPanel(cornerRadius = 18.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Shared Note (Mac ↔ S25)", color = AirGlassTokens.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            GlassActionPill("Sync Note", primary = false, enabled = macReady) {
                                ContinuityHub.updateSharedNote(context, "phone", noteDraft)
                                Toast.makeText(context, "Note synced to Mac", Toast.LENGTH_SHORT).show()
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .frostedGlass(RoundedCornerShape(10.dp), fill = Color(0x66060A0F), topGlowRadiusDp = 10.dp)
                                .padding(12.dp)
                        ) {
                            BasicTextField(
                                value = noteDraft,
                                onValueChange = { noteDraft = it },
                                cursorBrush = SolidColor(AirGlassTokens.Accent),
                                textStyle = TextStyle(color = AirGlassTokens.TextPrimary, fontSize = 13.sp),
                                decorationBox = { inner ->
                                    if (noteDraft.isEmpty()) Text("Shared scratchpad synced live with your Mac...", color = AirGlassTokens.TextMuted, fontSize = 13.sp)
                                    inner()
                                },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // Handoff & AirDrop Card
                GlassPanel(cornerRadius = 18.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Handoff & AirDrop to ${state.macPeer.name.ifBlank { "Mac" }}", color = AirGlassTokens.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .frostedGlass(RoundedCornerShape(10.dp), fill = Color(0x66060A0F), topGlowRadiusDp = 10.dp)
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                BasicTextField(
                                    value = handoffInput,
                                    onValueChange = { handoffInput = it },
                                    singleLine = true,
                                    cursorBrush = SolidColor(AirGlassTokens.Accent),
                                    textStyle = TextStyle(color = AirGlassTokens.TextPrimary, fontSize = 13.sp),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                    keyboardActions = KeyboardActions(onSend = {
                                        if (handoffInput.isNotBlank() && macReady) {
                                            onSendHandoff(handoffInput)
                                            handoffInput = ""
                                        }
                                    }),
                                    decorationBox = { inner ->
                                        if (handoffInput.isEmpty()) {
                                            Text("Paste URL or note to open on Mac...", color = AirGlassTokens.TextMuted, fontSize = 13.sp)
                                        }
                                        inner()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            GlassActionPill(
                                label = "Send",
                                primary = true,
                                enabled = macReady && handoffInput.isNotBlank(),
                                icon = Icons.AutoMirrored.Rounded.Send,
                                onClick = {
                                    onSendHandoff(handoffInput)
                                    handoffInput = ""
                                }
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(Modifier.weight(1f), Icons.Rounded.UploadFile, "AirDrop File", macReady, onClick = onAirDropFileToMac)
                            ContinuityMiniAction(Modifier.weight(1f), Icons.Rounded.CameraAlt, "Photo → Mac", macReady) { onCaptureToMac("photo") }
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ContinuityMiniAction(Modifier.weight(1f), Icons.Rounded.DocumentScanner, "Scan → Mac", macReady) { onCaptureToMac("document") }
                            ContinuityMiniAction(Modifier.weight(1f), Icons.Rounded.NotificationsActive, "Find Mac", macReady, onClick = onPingMac)
                        }
                    }
                }

                // Live Mac Telemetry
                if (macReady) {
                    GlassPanel(cornerRadius = 16.dp, fill = AirGlassTokens.GlassFillSubtle) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.LaptopMac, contentDescription = null, tint = AirGlassTokens.Live, modifier = Modifier.size(20.dp))
                                Column {
                                    Text(state.macPeer.name, color = AirGlassTokens.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = listOfNotNull(
                                            continuity.macPlatform.ifBlank { null },
                                            if (continuity.macTotalBytes > 0) "${BridgeConfig.formatBytes(continuity.macFreeBytes)} free" else null
                                        ).joinToString(" · "),
                                        color = AirGlassTokens.TextSecondary,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                            if (continuity.macHasBattery && continuity.macBatteryLevel >= 0) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (continuity.macBatteryCharging) {
                                        Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, tint = AirGlassTokens.Live, modifier = Modifier.size(16.dp))
                                    }
                                    Text(
                                        "${continuity.macBatteryLevel}%",
                                        color = AirGlassTokens.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
        }

        if (continuity.clipboardHistory.isNotEmpty()) {
            item { SectionTitle("Clipboard history") }
            items(continuity.clipboardHistory.take(8), key = { "${it.hash}-${it.tsMs}" }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            ContinuityHub.pasteItemToPhoneClipboard(context, item)
                            Toast.makeText(context, "Copied to S25 clipboard", Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 20.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = if (item.kind == "image") "[Image · ${item.mime}]" else item.text,
                            color = AirGlassTokens.TextPrimary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(text = item.origin.uppercase(), color = AirGlassTokens.TextMuted, fontSize = 11.sp)
                    }
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy", tint = AirGlassTokens.Accent, modifier = Modifier.size(16.dp))
                }
                GlassHairline(Modifier.padding(horizontal = 20.dp))
            }
        }
    }
}

@Composable
private fun ContinuityMiniAction(
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val fillColor = when {
        !enabled -> AirGlassTokens.GlassFillSubtle.copy(alpha = 0.4f)
        active -> AirGlassTokens.Live.copy(alpha = 0.16f)
        else -> AirGlassTokens.GlassFillSubtle
    }
    val tintColor = when {
        !enabled -> AirGlassTokens.TextMuted
        active -> AirGlassTokens.Live
        else -> AirGlassTokens.Accent
    }
    Row(
        modifier = modifier
            .frostedGlass(
                RoundedCornerShape(12.dp),
                fill = fillColor,
                highlightStrength = if (active) 1.35f else 1f,
                topGlowRadiusDp = 12.dp
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = label, tint = tintColor, modifier = Modifier.size(16.dp))
        Text(
            label,
            color = if (enabled) AirGlassTokens.TextPrimary else AirGlassTokens.TextMuted,
            fontSize = 12.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
