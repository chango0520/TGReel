package app.tgreel.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object ReelColors {
    val Black = Color(0xFF000000)
    val Surface = Color(0xFF121212)
    val SurfaceRaised = Color(0xFF1E1E1E)
    val Hairline = Color(0xFF262626)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFA0A0A0)
    val TextMuted = Color(0xFF666666)
    val LikeRed = Color(0xFFFF4D6D)
    val SaveGold = Color(0xFFFFD166)
}

private val OledColorScheme = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    background = ReelColors.Black,
    onBackground = ReelColors.TextPrimary,
    surface = ReelColors.Surface,
    onSurface = ReelColors.TextPrimary,
    surfaceVariant = ReelColors.SurfaceRaised,
    onSurfaceVariant = ReelColors.TextSecondary,
    error = Color(0xFFFF6B6B),
    outline = ReelColors.Hairline
)

@Composable
fun TGReelTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OledColorScheme,
        content = content
    )
}
