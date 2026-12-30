package com.tinyeq.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// Fast schwarz, Weiß und ein Blau, wie bei Weavay. Weitere Farben haben nur die Bänder und Warnungen.
val Ink = Color(0xFFF2F2F5)
val Muted = Color(0xFFA6A7B0)
val Accent = Color(0xFF3D7DFB)
val AccentLight = Color(0xFF8FC0FF)
val SceneBase = Color(0xFF0A0B0F)
private val Sheet = Color(0xFF1D1E24)

private val Colors = darkColorScheme(
    primary = AccentLight,
    onPrimary = Color(0xFF00183F),
    background = SceneBase,
    onBackground = Ink,
    surface = Sheet,
    onSurface = Ink,
    surfaceContainer = Sheet,
    surfaceContainerHigh = Sheet,
    onSurfaceVariant = Muted,
)

val GridColor = Color(0x14FFFFFF)
val ZeroLineColor = Color(0x40FFFFFF)
val LabelColor = Color(0x80FFFFFF)
val BypassCurveColor = Color(0xFF7C7E88)
val ClipColor = Color(0xFFFF453A)

private val BandColors = listOf(
    0xFFFF6961, 0xFFFF9F45, 0xFFFFD426, 0xFFB5E550, 0xFF30D158,
    0xFF40D5D0, 0xFF5AB8FF, 0xFF8E8CFF, 0xFFC77DFF, 0xFFFF6FA5,
    0xFFFFC2A8, 0xFFE6F2A0, 0xFF9AF0CF, 0xFFC3CCFF,
).map { Color(it) }

fun bandColor(index: Int): Color = BandColors[index % BandColors.size]

@Composable
fun TinyEqTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = Colors,
        shapes = Shapes(extraSmall = RoundedCornerShape(18.dp), extraLarge = RoundedCornerShape(28.dp)),
        content = content,
    )
}
