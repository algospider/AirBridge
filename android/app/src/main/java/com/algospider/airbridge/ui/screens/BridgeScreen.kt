package com.algospider.airbridge.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.algospider.airbridge.config.BridgeState
import com.algospider.airbridge.continuity.ContinuityPermissionStatus
import com.algospider.airbridge.ui.components.FlatRuleRow
import com.algospider.airbridge.ui.components.GlassActionPill
import com.algospider.airbridge.ui.components.GlassHairline
import com.algospider.airbridge.ui.components.GlassPanel
import com.algospider.airbridge.ui.components.SectionTitle
import com.algospider.airbridge.ui.components.TransferFlatRow
import com.algospider.airbridge.ui.theme.AirGlassTokens
import com.algospider.airbridge.ui.theme.frostedGlass

@Composable
fun BridgeScreen(
    state: BridgeState,
    permissions: ContinuityPermissionStatus,
    showToken: Boolean,
    showPairPanel: Boolean,
    manualHost: String,
    pairingBusy: Boolean,
    pairingMsg: String?,
    onGrantStorage: () -> Unit,
    onToggleServer: (Boolean) -> Unit,
    onToggleShowToken: () -> Unit,
    onCopyToken: () -> Unit,
    onTogglePairPanel: () -> Unit,
    onManualHostChange: (String) -> Unit,
    onConnectManual: () -> Unit,
    onOpenSystemFiles: () -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
    onRequestNotificationAccess: () -> Unit,
    onRequestAccessibilityControl: () -> Unit,
    onRequestRuntimeContinuityPerms: () -> Unit,
    onRequestDndPolicyAccess: () -> Unit,
    onOpenImeSettings: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        if (!state.hasAllFilesAccess) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AirGlassTokens.DangerGlassBg)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "All-files permission required to share storage",
                        color = AirGlassTokens.Danger,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f).padding(end = 12.dp)
                    )
                    GlassActionPill("Grant", primary = true, onClick = onGrantStorage)
                }
                HorizontalDivider(color = AirGlassTokens.Hairline)
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                GlassPanel(cornerRadius = 18.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = if (state.running) "Bridge live on Wi-Fi" else "Bridge stopped",
                                    color = AirGlassTokens.TextPrimary,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = if (state.running) "Storage, Clipboard, Messages & Calls ready" else "Zero battery or network activity",
                                    color = AirGlassTokens.TextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                            GlassActionPill(
                                label = if (state.running) "Stop" else "Start",
                                primary = !state.running,
                                enabled = state.hasAllFilesAccess,
                                icon = Icons.Rounded.PowerSettingsNew,
                                onClick = { onToggleServer(!state.running) }
                            )
                        }

                        GlassHairline()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Phone server", color = AirGlassTokens.TextMuted, fontSize = 11.sp)
                                Text(
                                    "${state.ipAddress}:${state.port}",
                                    color = AirGlassTokens.TextPrimary,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Mac peer", color = AirGlassTokens.TextMuted, fontSize = 11.sp)
                                Text(
                                    if (state.macPeer.isConfigured) "${state.macPeer.host}:${state.macPeer.port}" else "Searching...",
                                    color = if (state.macPeer.isConfigured) AirGlassTokens.Accent else AirGlassTokens.TextSecondary,
                                    fontSize = 13.sp,
                                    fontFamily = FontFamily.Monospace,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                        }
                    }
                }

                // Dual Frosted Glass Quick Action Buttons
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .frostedGlass(RoundedCornerShape(14.dp), fill = AirGlassTokens.GlassFillSubtle, topGlowRadiusDp = 14.dp)
                            .clickable(onClick = onOpenSystemFiles)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = AirGlassTokens.Accent, modifier = Modifier.size(17.dp))
                        Text("Mac Drive (Files)", color = AirGlassTokens.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .frostedGlass(RoundedCornerShape(14.dp), fill = AirGlassTokens.GlassFillSubtle, topGlowRadiusDp = 14.dp)
                            .clickable(onClick = onTogglePairPanel)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Link, contentDescription = null, tint = AirGlassTokens.TextSecondary, modifier = Modifier.size(17.dp))
                        Text("Connect Mac IP", color = AirGlassTokens.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }

                AnimatedVisibility(visible = showPairPanel) {
                    GlassPanel(cornerRadius = 14.dp, fill = AirGlassTokens.GlassFillElevated) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Enter your Mac LAN IP", color = AirGlassTokens.TextSecondary, fontSize = 12.sp)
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
                                        value = manualHost,
                                        onValueChange = onManualHostChange,
                                        singleLine = true,
                                        cursorBrush = SolidColor(AirGlassTokens.Accent),
                                        textStyle = TextStyle(
                                            color = AirGlassTokens.TextPrimary,
                                            fontSize = 14.sp,
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = { onConnectManual() }),
                                        decorationBox = { inner ->
                                            if (manualHost.isEmpty()) {
                                                Text(
                                                    "e.g. 192.168.1.50",
                                                    color = AirGlassTokens.TextMuted,
                                                    fontSize = 14.sp,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }
                                            inner()
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                GlassActionPill(
                                    label = if (pairingBusy) "..." else "Connect",
                                    primary = true,
                                    enabled = !pairingBusy,
                                    onClick = onConnectManual
                                )
                            }
                            pairingMsg?.let { Text(it, color = AirGlassTokens.Accent, fontSize = 12.sp) }
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
        }

        item {
            SectionTitle("Security & battery")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Pair token", color = AirGlassTokens.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = if (showToken) state.token else state.token.take(8) + "••••••••",
                        color = AirGlassTokens.TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (showToken) "Hide" else "Show",
                        color = AirGlassTokens.Accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.clickable(onClick = onToggleShowToken)
                    )
                    Icon(
                        Icons.Rounded.ContentCopy,
                        contentDescription = "Copy token",
                        tint = AirGlassTokens.TextSecondary,
                        modifier = Modifier.size(18.dp).clickable(onClick = onCopyToken)
                    )
                }
            }
            GlassHairline(Modifier.padding(horizontal = 20.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Auto-start on boot", color = AirGlassTokens.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Off keeps idle battery usage at zero", color = AirGlassTokens.TextSecondary, fontSize = 12.sp)
                }
                Switch(
                    checked = state.autoStart,
                    onCheckedChange = onToggleAutoStart,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = AirGlassTokens.AccentOnFill,
                        checkedTrackColor = AirGlassTokens.Accent
                    )
                )
            }
            HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
        }

        item {
            SectionTitle("Continuity permissions")
            PermissionStatusRow("Notification mirroring & media", permissions.notificationAccess, onRequestNotificationAccess)
            GlassHairline(Modifier.padding(horizontal = 20.dp))
            PermissionStatusRow("Wireless touch control (No USB needed)", permissions.accessibilityControl, onRequestAccessibilityControl)
            GlassHairline(Modifier.padding(horizontal = 20.dp))
            PermissionStatusRow(
                "SMS, Contacts, Calls, Camera & Mic",
                permissions.smsAccess && permissions.contactsAccess && permissions.phoneAndCallsAccess && permissions.cameraAccess && permissions.micAccess,
                onRequestRuntimeContinuityPerms
            )
            GlassHairline(Modifier.padding(horizontal = 20.dp))
            PermissionStatusRow("Focus / Do Not Disturb control", permissions.dndPolicyAccess, onRequestDndPolicyAccess)
            GlassHairline(Modifier.padding(horizontal = 20.dp))
            PermissionStatusRow("Clipboard Bridge Keyboard (optional)", permissions.clipboardImeEnabled, onOpenImeSettings)
            HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
        }

        item {
            SectionTitle("Sync & access")
            FlatRuleRow("/AirBridgeDrop", "~/PhoneSync/Drop", "2-way")
            FlatRuleRow("/College", "~/PhoneSync/College", "2-way")
            FlatRuleRow("/Documents", "~/PhoneSync/Documents", "2-way")
            FlatRuleRow("/Pictures/Screenshots", "~/PhoneSync/Screenshots", "Phone → Mac")
            FlatRuleRow(
                "Android Files App",
                if (state.skipNomedia) "On-demand · .nomedia excluded" else "On-demand · Mac",
                "SAF"
            )
            HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
        }

        item { SectionTitle("Recent activity") }

        if (state.recentEvents.isEmpty()) {
            item {
                Text(
                    "No recent transfers yet. Browse Mac Files or drop files into ~/PhoneSync.",
                    color = AirGlassTokens.TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                )
            }
        } else {
            items(state.recentEvents.take(8), key = { it.id }) { evt ->
                TransferFlatRow(evt)
                GlassHairline(Modifier.padding(horizontal = 20.dp))
            }
        }
    }
}

@Composable
private fun PermissionStatusRow(label: String, granted: Boolean, onAction: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onAction)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = AirGlassTokens.TextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f).padding(end = 10.dp))
        Text(
            text = if (granted) "Ready" else "Enable",
            color = if (granted) AirGlassTokens.Live else AirGlassTokens.Accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
