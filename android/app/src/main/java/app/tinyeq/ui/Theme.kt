package app.tinyeq.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Colors = darkColorScheme(
    primary = Color(0xFF4FC3F7),
    onPrimary = Color(0xFF00222E),
    secondary = Color(0xFF80CBC4),
    background = Color(0xFF0E1216),
    onBackground = Color(0xFFE3E7EB),
    surface = Color(0xFF151A20),
    onSurface = Color(0xFFE3E7EB),
    surfaceVariant = Color(0xFF1E252C),
    onSurfaceVariant = Color(0xFFA9B3BC),
)

val CurveBackground = Color(0xFF12171C)
val GridColor = Color(0x1FFFFFFF)
val ZeroLineColor = Color(0x47FFFFFF)
val LabelColor = Color(0x80FFFFFF)
val CurveColor = Color(0xFF4FC3F7)
val BypassCurveColor = Color(0xFF6B757E)
val ClipColor = Color(0xFFFF5252)

private val BandColors = listOf(
    0xFFEF5350, 0xFFFF7043, 0xFFFFCA28, 0xFFD4E157, 0xFF66BB6A,
    0xFF26C6DA, 0xFF42A5F5, 0xFF7E57C2, 0xFFAB47BC, 0xFFEC407A,
).map { Color(it) }

fun bandColor(index: Int): Color = BandColors[index % BandColors.size]

@Composable
fun TinyEqTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
