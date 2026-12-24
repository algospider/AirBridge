package com.algospider.airbridge.ui.components

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.algospider.airbridge.config.BridgeConfig
import com.algospider.airbridge.config.BridgeState
import com.algospider.airbridge.config.TransferEvent
import com.algospider.airbridge.ui.theme.AirGlassTokens
import com.algospider.airbridge.ui.theme.frostedGlass
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun GlassHairline(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier, thickness = 0.75.dp, color = AirGlassTokens.Divider)
}

@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 16.dp,
    fill: Color = AirGlassTokens.GlassFill,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .frostedGlass(
                shape = RoundedCornerShape(cornerRadius),
                fill = fill,
                topGlowRadiusDp = cornerRadius
            )
            .padding(16.dp),
        content = content
    )
}

@Composable
fun GlassHeader(
    state: BridgeState,
    onRefresh: () -> Unit,
    onQuit: () -> Unit
) {
    val dotColor by animateColorAsState(
        targetValue = if (state.running) AirGlassTokens.Live else AirGlassTokens.TextMuted,
        animationSpec = tween(220),
        label = "statusDot"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "AirBridge",
                    color = AirGlassTokens.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.3).sp
                )
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Text(
                    text = if (state.running) "Live" else "Stopped",
                    color = if (state.running) AirGlassTokens.Live else AirGlassTokens.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            Text(
                text = if (state.macPeer.isConfigured) {
                    "${Build.MODEL} ↔ ${state.macPeer.name}"
                } else {
                    "${Build.MODEL} · Dual glass sync"
                },
                color = AirGlassTokens.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .frostedGlass(CircleShape, fill = AirGlassTokens.GlassFillSubtle, topGlowRadiusDp = 20.dp)
                    .clickable(onClick = onRefresh),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh status", tint = AirGlassTokens.TextSecondary, modifier = Modifier.size(18.dp))
            }

            Row(
                modifier = Modifier
                    .frostedGlass(
                        shape = RoundedCornerShape(99.dp),
                        fill = AirGlassTokens.DangerGlassBg,
                        highlightStrength = 0.7f,
                        topGlowRadiusDp = 99.dp
                    )
                    .clickable(onClick = onQuit)
                    .padding(horizontal = 13.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Quit AirBridge", tint = AirGlassTokens.Danger, modifier = Modifier.size(14.dp))
                Text("Quit", color = AirGlassTokens.Danger, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
fun GlassTabBar(
    tabs: List<String>,
    selectedTab: Int,
    onSelect: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
    ) {
        tabs.forEachIndexed { idx, label ->
            val active = selectedTab == idx
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable { onSelect(idx) }
                    .padding(top = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = label,
                    color = if (active) AirGlassTokens.Accent else AirGlassTokens.TextSecondary,
                    fontSize = 14.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(if (active) AirGlassTokens.Accent else Color.Transparent)
                )
            }
        }
    }
    HorizontalDivider(thickness = 0.75.dp, color = AirGlassTokens.Hairline)
}

@Composable
fun GlassActionPill(
    label: String,
    primary: Boolean,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onClick: () -> Unit
) {
    val fill = when {
        !enabled -> AirGlassTokens.GlassFillSubtle
        primary -> AirGlassTokens.Accent
        else -> AirGlassTokens.GlassFillElevated
    }
    val fg = when {
        !enabled -> AirGlassTokens.TextMuted
        primary -> AirGlassTokens.AccentOnFill
        else -> AirGlassTokens.TextPrimary
    }
    Row(
        modifier = Modifier
            .frostedGlass(
                shape = RoundedCornerShape(99.dp),
                fill = fill,
                highlightStrength = if (primary) 1.2f else 0.9f,
                topGlowRadiusDp = 99.dp
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
        }
        Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
fun SectionTitle(title: String) {
    Text(
        text = title,
        color = AirGlassTokens.TextSecondary,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp)
    )
}

@Composable
fun MiniStat(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = AirGlassTokens.TextMuted, fontSize = 11.sp)
        Text(
            value,
            color = AirGlassTokens.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
    }
}

@Composable
fun FlatRuleRow(phonePath: String, macPath: String, mode: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(phonePath, color = AirGlassTokens.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(macPath, color = AirGlassTokens.TextSecondary, fontSize = 12.sp)
        }
        Text(mode, color = AirGlassTokens.TextMuted, fontSize = 12.sp)
    }
    GlassHairline(Modifier.padding(horizontal = 20.dp))
}

@Composable
fun TransferFlatRow(evt: TransferEvent) {
    val timeStr = remember(evt.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(evt.timestampMs))
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val icon = if (evt.direction == "UP") Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward
        Icon(icon, contentDescription = null, tint = AirGlassTokens.Accent, modifier = Modifier.size(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                evt.path.ifEmpty { "/" },
                color = AirGlassTokens.TextPrimary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${evt.direction} · ${BridgeConfig.formatBytes(evt.bytes)} · $timeStr",
                color = AirGlassTokens.TextMuted,
                fontSize = 11.sp,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
        }
    }
}
