package com.algospider.airbridge.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LaptopMac
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.BridgeState
import com.algospider.airbridge.config.MacEntry
import com.algospider.airbridge.config.MacOverview
import com.algospider.airbridge.ui.components.GlassActionPill
import com.algospider.airbridge.ui.components.GlassHairline
import com.algospider.airbridge.ui.theme.AirGlassTokens
import com.algospider.airbridge.ui.theme.frostedGlass

@Composable
fun MacFilesScreen(
    state: BridgeState,
    macPath: String,
    macSort: String,
    macEntries: List<MacEntry>,
    macOverview: MacOverview?,
    macBusy: Boolean,
    macError: String?,
    onNavigate: (String) -> Unit,
    onCycleSort: () -> Unit,
    onOpenSystemFiles: () -> Unit,
    onPinMacDrive: () -> Unit,
    onUpload: () -> Unit,
    onDownloadFile: (MacEntry) -> Unit,
    onRetry: () -> Unit,
    onOpenPairHelp: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (macPath.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .frostedGlass(CircleShape, fill = AirGlassTokens.GlassFillSubtle, topGlowRadiusDp = 16.dp)
                            .clickable { onNavigate(macPath.substringBeforeLast('/', "")) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Up", tint = AirGlassTokens.TextPrimary, modifier = Modifier.size(16.dp))
                    }
                } else {
                    Icon(Icons.Rounded.LaptopMac, contentDescription = null, tint = AirGlassTokens.Accent, modifier = Modifier.size(18.dp))
                }
                Column {
                    Text(
                        text = if (macPath.isEmpty()) "${macOverview?.name ?: state.macPeer.name} Home" else "~/$macPath",
                        color = AirGlassTokens.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    macOverview?.let {
                        Text(
                            "${BridgeConfig.formatBytes(it.freeBytes)} free · ${sortLabel(macSort)}",
                            color = AirGlassTokens.TextSecondary,
                            fontSize = 12.sp,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .frostedGlass(CircleShape, fill = AirGlassTokens.GlassFillSubtle, topGlowRadiusDp = 17.dp)
                        .clickable(onClick = onCycleSort),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort", tint = AirGlassTokens.TextSecondary, modifier = Modifier.size(16.dp))
                }
                GlassActionPill(
                    label = "Upload",
                    primary = false,
                    enabled = state.macPeer.isConfigured && !macBusy,
                    icon = Icons.Rounded.UploadFile,
                    onClick = onUpload
                )
            }
        }

        val shortcuts = remember(macOverview) {
            listOf("Home") + (macOverview?.shortcuts ?: listOf("Desktop", "Downloads", "Documents", "PhoneSync"))
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(bottom = 10.dp)
        ) {
            items(shortcuts) { sc ->
                val target = if (sc == "Home") "" else sc
                val selected = if (sc == "Home") macPath.isEmpty() else (macPath == sc || macPath.startsWith("$sc/"))
                Box(
                    modifier = Modifier
                        .frostedGlass(
                            shape = RoundedCornerShape(99.dp),
                            fill = if (selected) AirGlassTokens.Accent.copy(alpha = 0.20f) else AirGlassTokens.GlassFillSubtle,
                            highlightStrength = if (selected) 1.25f else 0.8f,
                            topGlowRadiusDp = 99.dp
                        )
                        .clickable { onNavigate(target) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = sc,
                        color = if (selected) AirGlassTokens.Accent else AirGlassTokens.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }

        if (macBusy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = AirGlassTokens.Accent,
                trackColor = AirGlassTokens.GlassFillSubtle
            )
        } else {
            HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
        }

        if (macError != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(macError, color = AirGlassTokens.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(
                    "Open AirBridge on your Mac on the same Wi-Fi, or enter your Mac IP manually.",
                    color = AirGlassTokens.TextSecondary,
                    fontSize = 13.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassActionPill("Retry", primary = true, onClick = onRetry)
                    GlassActionPill("Connect IP", primary = false, onClick = onOpenPairHelp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item(key = "saf_banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenSystemFiles)
                            .padding(horizontal = 20.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = AirGlassTokens.Accent, modifier = Modifier.size(16.dp))
                                Text(
                                    "Open Mac drive in System Files",
                                    color = AirGlassTokens.Accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Text(
                                "Mounts beside Internal Storage in System Files & pickers (Files by Google limits non-root drives)",
                                color = AirGlassTokens.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .frostedGlass(CircleShape, fill = AirGlassTokens.GlassFillSubtle, topGlowRadiusDp = 15.dp)
                                    .clickable(onClick = onPinMacDrive),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.AddToHomeScreen, contentDescription = "Pin Mac Drive to Home", tint = AirGlassTokens.TextSecondary, modifier = Modifier.size(15.dp))
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = AirGlassTokens.Accent, modifier = Modifier.size(16.dp))
                        }
                    }
                    GlassHairline()
                }

                items(macEntries, key = { it.path }) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (entry.isDir) onNavigate(entry.path) else onDownloadFile(entry)
                            }
                            .padding(horizontal = 20.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            if (entry.isDir) Icons.Rounded.Folder else Icons.Rounded.Description,
                            contentDescription = null,
                            tint = if (entry.isDir) AirGlassTokens.Accent else AirGlassTokens.TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                entry.name,
                                color = if (entry.name.startsWith(".")) AirGlassTokens.TextSecondary else AirGlassTokens.TextPrimary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!entry.isDir) {
                                Text(
                                    BridgeConfig.formatBytes(entry.size),
                                    color = AirGlassTokens.TextMuted,
                                    fontSize = 11.sp,
                                    style = TextStyle(fontFeatureSettings = "tnum")
                                )
                            }
                        }
                        if (entry.isDir) {
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = AirGlassTokens.TextMuted, modifier = Modifier.size(17.dp))
                        } else {
                            Icon(Icons.Rounded.Download, contentDescription = "Save", tint = AirGlassTokens.TextSecondary, modifier = Modifier.size(17.dp))
                        }
                    }
                    GlassHairline(Modifier.padding(start = 52.dp, end = 20.dp))
                }
            }
        }
    }
}

private fun sortLabel(sort: String): String = when (sort) {
    "mtime" -> "Newest"
    "size" -> "Largest"
    else -> "A-Z"
}
