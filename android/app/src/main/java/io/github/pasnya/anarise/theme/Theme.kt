package io.github.pasnya.anarise.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val LightColorScheme = lightColorScheme(
    primary = ElectricNeon,
    secondary = CyanAccent,
    tertiary = ElectricNeon,
    background = Charcoal,
    surface = SlateGray,
    surfaceVariant = androidx.compose.ui.graphics.Color(0xFFEDF2EE),
    primaryContainer = androidx.compose.ui.graphics.Color(0xFFEDF5F1),
    secondaryContainer = androidx.compose.ui.graphics.Color(0xFFEDF5F1),
    onPrimary = androidx.compose.ui.graphics.Color.White,
    onSecondary = androidx.compose.ui.graphics.Color.White,
    onTertiary = androidx.compose.ui.graphics.Color.White,
    onBackground = WhiteText,
    onSurface = WhiteText,
    onSurfaceVariant = GrayText,
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF7FDBC5), secondary = Color(0xFF7FDBC5), tertiary = Color(0xFF86DFBC),
    background = Color(0xFF101917), surface = Color(0xFF1A2724), surfaceVariant = Color(0xFF233631),
    surfaceContainer = Color(0xFF1A2724), surfaceContainerHigh = Color(0xFF233631),
    surfaceContainerHighest = Color(0xFF2A403A), surfaceContainerLow = Color(0xFF15211E),
    primaryContainer = Color(0xFF203D35), secondaryContainer = Color(0xFF203D35),
    onPrimaryContainer = Color(0xFFAAEFDC), onSecondaryContainer = Color(0xFFAAEFDC),
    onPrimary = Color(0xFF102C25), onSecondary = Color(0xFF102C25),
    onBackground = Color(0xFFE5F1EC), onSurface = Color(0xFFE5F1EC),
    onSurfaceVariant = Color(0xFFACBFB7), outline = Color(0xFF79978F),
    outlineVariant = Color(0xFF435F57), error = Color(0xFFFF968B)
)

@Composable
fun VlessVPNTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.background.toArgb()
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
