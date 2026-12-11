package rs.lostcity.client377.shell.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val LostGreen = Color(0xFF04A800)
val LostBackground = Color(0xFF050805)
val LostSurface = Color(0xFF0B120B)
val LostSurfaceVariant = Color(0xFF16220F)
val LostText = Color(0xFFD8F0D0)
val LostTextDim = Color(0xFF9DB892)
val LostAmber = Color(0xFFE0B000)
val LostRed = Color(0xFFFF5544)

private val LostScheme = darkColorScheme(
    primary = LostGreen,
    onPrimary = Color(0xFF001A00),
    background = LostBackground,
    onBackground = LostText,
    surface = LostSurface,
    onSurface = LostText,
    surfaceVariant = LostSurfaceVariant,
    onSurfaceVariant = LostTextDim,
    error = LostRed,
    onError = Color(0xFF2B0000),
)

/**
 * The one screen the port deliberately *does* build with Material: shell
 * plumbing only (plan §6). The game itself is canvas-rendered.
 */
@Composable
fun LostTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = LostScheme, content = content)
}
