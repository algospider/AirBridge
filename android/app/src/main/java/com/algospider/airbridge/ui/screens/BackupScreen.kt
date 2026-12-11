package com.algospider.airbridge.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.BridgeState
import com.algospider.airbridge.ui.components.GlassActionPill
import com.algospider.airbridge.ui.components.GlassHairline
import com.algospider.airbridge.ui.components.GlassPanel
import com.algospider.airbridge.ui.components.MiniStat
import com.algospider.airbridge.ui.components.SectionTitle
import com.algospider.airbridge.ui.theme.AirGlassTokens

@Composable
fun BackupScreen(
    state: BridgeState,
    onToggleSkipNomedia: (Boolean) -> Unit,
    onToggleHideDropGallery: (Boolean) -> Unit,
    onTidyClutter: () -> Unit
) {
    val st = state.storage
    val usedRatio = if (st.totalBytes > 0L) (st.usedBytes.toFloat() / st.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
                GlassPanel(cornerRadius = 18.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Phone storage", color = AirGlassTokens.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                            Text(
                                "${BridgeConfig.formatBytes(st.freeBytes)} free",
                                color = AirGlassTokens.Accent,
                                fontSize = 13.sp,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(99.dp))
                                .background(AirGlassTokens.GlassFillSubtle)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(usedRatio)
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(AirGlassTokens.Accent)
                            )
                        }

                        GlassHairline()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            MiniStat("Camera", BridgeConfig.formatBytes(st.dcimBytes))
                            MiniStat("Download", BridgeConfig.formatBytes(st.downloadBytes))
                            MiniStat("Docs", BridgeConfig.formatBytes(st.documentsBytes))
                            MiniStat("Pictures", BridgeConfig.formatBytes(st.picturesBytes))
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
        }

        item {
            SectionTitle("Privacy & .nomedia rules")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Hide .nomedia & thumbnail folders", color = AirGlassTokens.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Skips .nomedia and .thumbnails so cached or excluded media stays hidden across wireless browsing",
                        color = AirGlassTokens.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = state.skipNomedia,
                    onCheckedChange = onToggleSkipNomedia,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = AirGlassTokens.AccentOnFill,
                        checkedTrackColor = AirGlassTokens.Accent
                    )
                )
            }
            GlassHairline(Modifier.padding(horizontal = 20.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Hide Drop folder from Gallery (.nomedia)", color = AirGlassTokens.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "Places .nomedia in /AirBridgeDrop so pulled Mac files don't auto-backup to Gallery or Google Photos",
                        color = AirGlassTokens.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = state.hideDropFromGallery,
                    onCheckedChange = onToggleHideDropGallery,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = AirGlassTokens.AccentOnFill,
                        checkedTrackColor = AirGlassTokens.Accent
                    )
                )
            }
            HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
        }

        if (st.clutterFiles.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f).padding(end = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.CleaningServices, contentDescription = null, tint = AirGlassTokens.Accent, modifier = Modifier.size(18.dp))
                        Column {
                            Text("${st.clutterFiles.size} stray XML dumps in root", color = AirGlassTokens.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            Text("Move to /AirBridgeTrash safely", color = AirGlassTokens.TextSecondary, fontSize = 12.sp)
                        }
                    }
                    GlassActionPill("Tidy", primary = true, onClick = onTidyClutter)
                }
                HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
            }
        }
    }
}
