package com.needledrop.ui

import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.isSpecified

/** True in daylight mode: drawings use thicker strokes. */
val LocalDaylight = staticCompositionLocalOf { false }
const val DAYLIGHT_TEXT_SCALE = 1.2f
/** Stroke widths in daylight mode (waveforms, beat ticks, playhead). */
const val DAYLIGHT_STROKE_SCALE = 1.5f

// Black on white with dark accents: every text colour >= 7:1, every drawing colour >= 4.5:1 against white.
private val Daylight = lightColorScheme(
    primary = Color(0xFF0B3D91), onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E2FF), onPrimaryContainer = Color.Black,
    secondary = Color(0xFF7A1F5C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFD8EC), onSecondaryContainer = Color.Black,
    background = Color.White, onBackground = Color.Black,
    surface = Color.White, onSurface = Color.Black,
    surfaceVariant = Color(0xFFE6E6E6), onSurfaceVariant = Color.Black,
    outline = Color(0xFF3D3D3D), outlineVariant = Color(0xFF6B6B6B),
    error = Color(0xFFB00020), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color.Black,
)

private fun TextStyle.scaled(k: Float) = copy(
    fontSize = if (fontSize.isSpecified) fontSize * k else fontSize,
    lineHeight = if (lineHeight.isSpecified) lineHeight * k else lineHeight,
)

private val DaylightType = Typography().let { t ->
    val k = DAYLIGHT_TEXT_SCALE
    Typography(
        displayLarge = t.displayLarge.scaled(k), displayMedium = t.displayMedium.scaled(k), displaySmall = t.displaySmall.scaled(k),
        headlineLarge = t.headlineLarge.scaled(k), headlineMedium = t.headlineMedium.scaled(k), headlineSmall = t.headlineSmall.scaled(k),
        titleLarge = t.titleLarge.scaled(k), titleMedium = t.titleMedium.scaled(k), titleSmall = t.titleSmall.scaled(k),
        bodyLarge = t.bodyLarge.scaled(k), bodyMedium = t.bodyMedium.scaled(k), bodySmall = t.bodySmall.scaled(k),
        labelLarge = t.labelLarge.scaled(k), labelMedium = t.labelMedium.scaled(k), labelSmall = t.labelSmall.scaled(k),
    )
}

/** Night (the usual dark scheme) or daylight (high contrast, 1.2x text, thicker drawings) for a sunny beach. */
@Composable
fun NdTheme(daylight: Boolean, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDaylight provides daylight) {
        if (daylight) MaterialTheme(colorScheme = Daylight, typography = DaylightType, content = content)
        else MaterialTheme(colorScheme = darkColorScheme(), content = content)
    }
}

/** WCAG 2 contrast ratio (1..21) between two colours. */
fun contrastRatio(a: Color, b: Color): Double {
    val la = a.luminance().toDouble()
    val lb = b.luminance().toDouble()
    return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
}

@Composable
fun SunButton(daylight: Boolean, onToggle: () -> Unit) =
    FilterChip(selected = daylight, onClick = onToggle, label = { Text("☀") },
        modifier = Modifier.semantics { contentDescription = "Daylight mode" })
