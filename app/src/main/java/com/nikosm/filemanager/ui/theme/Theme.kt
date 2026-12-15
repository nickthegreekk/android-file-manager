package com.nikosm.filemanager.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import com.nikosm.filemanager.data.Prefs

/**
 * Material 3 (material3 1.5.0, pinned over the BOM's 1.4.0 for the Expressive pieces), with the
 * expressive motion scheme: springy, larger shape changes — the "2027" feel, not a 2019 list.
 *
 * Settings drive it: theme mode (system / light / dark), wallpaper colours ("Material You") on
 * Android 12+, and when those are off a scheme built from the chosen accent colour.
 */
@Composable
fun FileManagerTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val themeMode by Prefs.themeMode.collectAsState()
    val useDynamic by Prefs.dynamicColor.collectAsState()
    val accent by Prefs.accentColor.collectAsState()
    val dark = when (themeMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val colors = when {
        useDynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dark -> dynamicDarkColorScheme(context)
        useDynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicLightColorScheme(context)
        else -> seedScheme(accentHexToColor(accent), dark)
    }
    MaterialTheme(
        colorScheme = colors,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}

/** "#RRGGBB" → Color; a broken value falls back to the Material violet. */
fun accentHexToColor(hex: String): Color = try {
    Color(android.graphics.Color.parseColor(hex))
} catch (e: Exception) {
    Color(0xFF6750A4)
}

private fun onColor(bg: Color): Color = if (bg.luminance() > 0.5f) Color(0xFF101010) else Color.White

/** Light/dark scheme from one seed colour, used when wallpaper colours are off or unsupported. */
private fun seedScheme(seed: Color, dark: Boolean) = if (dark) {
    val primary = lerp(seed, Color.White, 0.45f)
    darkColorScheme(
        primary = primary,
        onPrimary = lerp(seed, Color.Black, 0.75f),
        primaryContainer = lerp(seed, Color.Black, 0.45f),
        onPrimaryContainer = lerp(seed, Color.White, 0.85f),
        secondary = lerp(seed, Color.White, 0.6f),
        onSecondary = lerp(seed, Color.Black, 0.8f),
        secondaryContainer = lerp(seed, Color.Black, 0.5f),
        onSecondaryContainer = lerp(seed, Color.White, 0.9f),
        tertiary = lerp(seed, Color.White, 0.55f),
        surfaceTint = primary,
    )
} else {
    val secondary = lerp(seed, Color.Black, 0.15f)
    lightColorScheme(
        primary = seed,
        onPrimary = onColor(seed),
        primaryContainer = lerp(seed, Color.White, 0.82f),
        onPrimaryContainer = lerp(seed, Color.Black, 0.55f),
        secondary = secondary,
        onSecondary = onColor(secondary),
        secondaryContainer = lerp(seed, Color.White, 0.85f),
        onSecondaryContainer = lerp(seed, Color.Black, 0.6f),
        tertiary = lerp(seed, Color.Black, 0.3f),
        surfaceTint = seed,
    )
}
