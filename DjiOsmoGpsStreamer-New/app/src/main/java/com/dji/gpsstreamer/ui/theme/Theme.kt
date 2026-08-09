package com.dji.gpsstreamer.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// HSL Tailored premium color palette (Dark Mode)
val BackgroundDark = Color(0xFF070B19) // Very deep navy
val SurfaceDark = Color(0xFF121A30) // Deep slate card background
val SurfaceBorderDark = Color(0x3300E5FF) // Translucent cyan border
val PrimaryCyan = Color(0xFF00E5FF) // Vibrant Cyan accent
val SecondaryTeal = Color(0xFF00BFA5) // Smooth Teal accent
val TextPrimary = Color(0xFFF8FAFC) // Slate-50 bright text
val TextSecondary = Color(0xFF94A3B8) // Slate-400 muted text
val AccentRose = Color(0xFFFF2A6D) // Neon Rose/Red for status/errors
val StatusSuccess = Color(0xFF05D9E8) // Bright active cyan

private val DarkColorScheme = darkColorScheme(
    primary = PrimaryCyan,
    secondary = SecondaryTeal,
    background = BackgroundDark,
    surface = SurfaceDark,
    onPrimary = Color.Black,
    onSecondary = Color.Black,
    onBackground = TextPrimary,
    onSurface = TextPrimary,
    error = AccentRose
)

@Composable
fun DjiOsmoGpsStreamerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    // Force dark theme for a premium cyber/telemetry dashboard look
    MaterialTheme(
        colorScheme = DarkColorScheme,
        content = content
    )
}
