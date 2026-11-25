// OASX 0.3.25 theme adapted from OASX/lib/config/theme.dart & app_colors.dart (GPL-3.0).
package com.oas.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Exposed so OASX accent tokens can pick their light/dark variant without re-reading the setting. */
val LocalOasDark = staticCompositionLocalOf { false }

// OASX 0.3.25 light palette: bg #F3F4F7 / panel #FFFFFF / card #F7F8FA / surface2 #EDEFF3 / surface3 #F0F2F5.
private val OasxLight = lightColorScheme(
    primary = Color(0xFF0E9E7A), onPrimary = Color.White,
    primaryContainer = Color(0xFFDFF5EE), onPrimaryContainer = Color(0xFF04342C),
    secondary = Color(0xFF4A635C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCDE8DE), onSecondaryContainer = Color(0xFF10241E),
    tertiary = Color(0xFF6B6F76), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE3E5EA), onTertiaryContainer = Color(0xFF232830),
    background = Color(0xFFF3F4F7), onBackground = Color(0xFF1B1F24),
    surface = Color(0xFFF3F4F7), onSurface = Color(0xFF1B1F24),
    surfaceVariant = Color(0xFFF0F2F5), onSurfaceVariant = Color(0xFF5A6472),
    outline = Color(0xFF8B94A3), outlineVariant = Color(0xFFE1E5EB),
    error = Color(0xFFDC2626), onError = Color.White,
    errorContainer = Color(0xFFFCEBEB), onErrorContainer = Color(0xFF501313),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF0F2F5),
    surfaceContainer = Color(0xFFF7F8FA), surfaceContainerHigh = Color(0xFFEDEFF3),
    surfaceContainerHighest = Color(0xFFEDEFF3),
    inverseSurface = Color(0xFF1B1F24), inverseOnSurface = Color(0xFFF3F4F7)
)

// OASX 0.3.25 dark palette: bg #191C21 / panel #20242A / card #282D35 / surface2 #2F353E / surface3 #232830.
// Deliberately dark grey instead of pure black: body contrast lands near 10.7:1 to avoid halation.
private val OasxDark = darkColorScheme(
    primary = Color(0xFF3CBFA0), onPrimary = Color(0xFF04342C),
    primaryContainer = Color(0xFF16332C), onPrimaryContainer = Color(0xFF9FE1CB),
    secondary = Color(0xFFB2CCC3), onSecondary = Color(0xFF1B2E28),
    secondaryContainer = Color(0xFF334B44), onSecondaryContainer = Color(0xFFCDE8DE),
    tertiary = Color(0xFFC3C7CE), onTertiary = Color(0xFF2A2F36),
    tertiaryContainer = Color(0xFF3A3F47), onTertiaryContainer = Color(0xFFE3E5EA),
    background = Color(0xFF191C21), onBackground = Color(0xFFC6CED9),
    surface = Color(0xFF191C21), onSurface = Color(0xFFC6CED9),
    surfaceVariant = Color(0xFF232830), onSurfaceVariant = Color(0xFF9BA5B2),
    outline = Color(0xFF848D9A), outlineVariant = Color(0xFF343B45),
    error = Color(0xFFDB5A5E), onError = Color(0xFF2A0F10),
    errorContainer = Color(0xFF501313), onErrorContainer = Color(0xFFF7C1C1),
    surfaceContainerLowest = Color(0xFF20242A), surfaceContainerLow = Color(0xFF232830),
    surfaceContainer = Color(0xFF282D35), surfaceContainerHigh = Color(0xFF2F353E),
    surfaceContainerHighest = Color(0xFF2F353E),
    inverseSurface = Color(0xFFC6CED9), inverseOnSurface = Color(0xFF191C21)
)

@Composable
fun OasTheme(mode: String = "system", content: @Composable () -> Unit) {
    val dark = when(mode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
    CompositionLocalProvider(LocalOasDark provides dark) {
        MaterialTheme(
            colorScheme = if(dark) OasxDark else OasxLight,
            shapes = Shapes(
                extraSmall = RoundedCornerShape(4.dp),
                small = RoundedCornerShape(OasDesignTokens.Radius.button),
                medium = RoundedCornerShape(OasDesignTokens.Radius.card),
                large = RoundedCornerShape(OasDesignTokens.Radius.dialog),
                extraLarge = RoundedCornerShape(16.dp)
            ),
            content = content
        )
    }
}
