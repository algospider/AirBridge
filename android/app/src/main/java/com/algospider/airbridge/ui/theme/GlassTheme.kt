package com.algospider.airbridge.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object AirGlassTokens {
    val CanvasObsidian = Color(0xFF060A0F)
    val GlassFill = Color(0x8C101823)
    val GlassFillSubtle = Color(0x660C131C)
    val GlassFillElevated = Color(0xAD15202E)
    val Hairline = Color(0x18FFFFFF)
    val Divider = Color(0x11FFFFFF)
    val Accent = Color(0xFF7CC6F8)
    val AccentOnFill = Color(0xFF05131F)
    val Live = Color(0xFF5CE0A8)
    val Danger = Color(0xFFF08A8A)
    val DangerGlassBg = Color(0x73321319)
    val TextPrimary = Color(0xFFF4F8FC)
    val TextSecondary = Color(0xFF93A5B8)
    val TextMuted = Color(0xFF617488)
}

fun specularGlassBorder(strength: Float = 1f): Brush = Brush.linearGradient(
    colorStops = arrayOf(
        0.0f to Color.White.copy(alpha = (0.28f * strength).coerceIn(0f, 0.45f)),
        0.48f to Color.White.copy(alpha = 0.06f),
        1.0f to Color.White.copy(alpha = (0.14f * strength).coerceIn(0f, 0.30f))
    ),
    start = Offset.Zero,
    end = Offset(900f, 900f)
)

fun Modifier.frostedGlass(
    shape: Shape,
    fill: Color = AirGlassTokens.GlassFill,
    borderWidth: Dp = 1.dp,
    highlightStrength: Float = 1f,
    topGlowRadiusDp: Dp = 16.dp
): Modifier = this
    .clip(shape)
    .background(fill)
    .drawBehind {
        drawRoundRect(
            brush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = 0.075f * highlightStrength),
                0.30f to Color.Transparent
            ),
            cornerRadius = CornerRadius(topGlowRadiusDp.toPx(), topGlowRadiusDp.toPx())
        )
    }
    .border(borderWidth, specularGlassBorder(highlightStrength), shape)

@Composable
fun AtmosphericGlassBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AirGlassTokens.CanvasObsidian)
    ) {
        // Hardware-blurred light diffusion orbs strictly on background layer so foreground glass refracts depth smoothly
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .blur(92.dp)
        ) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(AirGlassTokens.Accent.copy(alpha = 0.24f), Color.Transparent),
                    center = Offset(size.width * 0.88f, size.height * 0.09f),
                    radius = size.width * 0.65f
                ),
                center = Offset(size.width * 0.88f, size.height * 0.09f),
                radius = size.width * 0.65f
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(AirGlassTokens.Live.copy(alpha = 0.14f), Color.Transparent),
                    center = Offset(size.width * 0.12f, size.height * 0.82f),
                    radius = size.width * 0.60f
                ),
                center = Offset(size.width * 0.12f, size.height * 0.82f),
                radius = size.width * 0.60f
            )
        }
        content()
    }
}
