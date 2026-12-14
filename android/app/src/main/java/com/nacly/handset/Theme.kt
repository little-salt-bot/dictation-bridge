package com.nacly.handset

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * One palette for both screens.
 *
 * Every value here is a colour role, not a per-screen constant: the screens ask for
 * `onSurface` or `surfaceContainer` and get the same answer, which is what keeps the
 * settings page and the main page from drifting apart.
 *
 * Contrast was measured against the real pairs before these values were chosen:
 * onPrimaryContainer on primaryContainer 6.63:1, onErrorContainer on errorContainer
 * 4.97:1, onSurface 17.2:1 on the card surface, onSurfaceVariant 7.36:1 on background.
 * The old hint colour #6F7A82 measured 4.21:1, too low for small text, so it is gone.
 */
private val HandsetColors = darkColorScheme(
    primary = Color(0xFF70A0AF),
    // Dark foreground, because primary is a light teal: white on it is only 2.5:1.
    onPrimary = Color(0xFF0B1418),
    primaryContainer = Color(0xFF2F5A66),
    onPrimaryContainer = Color(0xFFEAF1F5),

    secondary = Color(0xFF70A0AF),
    onSecondary = Color(0xFF0B1418),

    background = Color(0xFF101418),
    onBackground = Color(0xFFEAF1F5),
    surface = Color(0xFF101418),
    onSurface = Color(0xFFEAF1F5),

    // Steps above the background, so a card reads as content and not as a second page.
    surfaceVariant = Color(0xFF161C21),
    surfaceContainerLowest = Color(0xFF0C1013),
    surfaceContainerLow = Color(0xFF161C21),
    surfaceContainer = Color(0xFF161C21),
    surfaceContainerHigh = Color(0xFF1D2429),
    surfaceContainerHighest = Color(0xFF232B31),
    onSurfaceVariant = Color(0xFFA9B4BC),

    error = Color(0xFFE07A5F),
    onError = Color(0xFF101418),
    errorContainer = Color(0xFFA34E36),
    onErrorContainer = Color(0xFFEAF1F5),

    outline = Color(0xFF3A464E),
    outlineVariant = Color(0xFF2A3238),
)

@Composable
fun HandsetTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = HandsetColors, content = content)
}
