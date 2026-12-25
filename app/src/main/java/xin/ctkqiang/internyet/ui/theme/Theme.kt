package xin.ctkqiang.internyet.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object InterNyetColors {
    val Obsidian = Color(0xFF0B0D10)
    val Surface = Color(0xFF14181F)
    val SurfaceRaised = Color(0xFF1D232D)
    val Border = Color(0xFF2B3442)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextMuted = Color(0xFF94A3B8)
    val SignalGreen = Color(0xFF22C55E)
    val TransmitRed = Color(0xFFEF4444)
    val CautionAmber = Color(0xFFF59E0B)
    val IdleSteel = Color(0xFF64748B)
}

private val InterNyetDarkScheme = darkColorScheme(
    primary = InterNyetColors.SignalGreen,
    onPrimary = Color.Black,
    secondary = InterNyetColors.IdleSteel,
    onSecondary = Color.White,
    error = InterNyetColors.TransmitRed,
    onError = Color.White,
    background = InterNyetColors.Obsidian,
    onBackground = InterNyetColors.TextPrimary,
    surface = InterNyetColors.Surface,
    onSurface = InterNyetColors.TextPrimary,
    surfaceVariant = InterNyetColors.SurfaceRaised,
    onSurfaceVariant = InterNyetColors.TextMuted,
    outline = InterNyetColors.Border
)

@Composable
fun InterNyetTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = InterNyetDarkScheme,
        content = content
    )
}
