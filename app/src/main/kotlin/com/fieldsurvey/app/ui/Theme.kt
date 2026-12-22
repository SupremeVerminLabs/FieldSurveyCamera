package com.fieldsurvey.app.ui

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Dark = darkColorScheme(
    primary = Color(0xFFFFE066), onPrimary = Color(0xFF1B2A1F),
    secondary = Color(0xFF9BD6A8), background = Color(0xFF101510), surface = Color(0xFF181F18),
    onBackground = Color(0xFFE8EDE8), onSurface = Color(0xFFE8EDE8), error = Color(0xFFFF8A80),
)

/** Camping and Engineering recolour every screen; Classic keeps the original scheme exactly. */
private fun schemeFor(look: SurveyLook): ColorScheme = if (look == SurveyLook.Classic) Dark else darkColorScheme(
    primary = look.primary, onPrimary = look.onPrimary, secondary = look.secondary, onSecondary = look.onPrimary, tertiary = look.secondary,
    background = look.screenBg, surface = look.cardBg, onBackground = Color(0xFFEAF0EC), onSurface = Color(0xFFEAF0EC),
    surfaceVariant = look.cardBg, onSurfaceVariant = look.muted,
    primaryContainer = look.cardBg, onPrimaryContainer = look.primary,
    secondaryContainer = look.cardBg, onSecondaryContainer = Color(0xFFEAF0EC),
    surfaceContainer = look.cardBg, surfaceContainerHigh = look.cardBg, surfaceContainerHighest = look.cardBg, surfaceContainerLow = look.screenBg,
    outline = look.muted.copy(alpha = 0.6f), outlineVariant = look.muted.copy(alpha = 0.3f), error = Color(0xFFFF8A80),
)

/** Camping: serif headings. Engineering: monospace headings and labels. Classic: the default type. */
private fun typographyFor(look: SurveyLook): Typography {
    val t = Typography()
    return when (look) {
        SurveyLook.Classic -> t
        SurveyLook.Camping -> t.copy(
            headlineLarge = t.headlineLarge.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold),
            headlineMedium = t.headlineMedium.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold),
            headlineSmall = t.headlineSmall.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold),
            titleLarge = t.titleLarge.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold),
            titleMedium = t.titleMedium.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold),
        )
        SurveyLook.Engineering -> t.copy(
            headlineLarge = t.headlineLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
            headlineMedium = t.headlineMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
            headlineSmall = t.headlineSmall.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
            titleLarge = t.titleLarge.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
            titleMedium = t.titleMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
            labelLarge = t.labelLarge.copy(fontFamily = FontFamily.Monospace),
            labelMedium = t.labelMedium.copy(fontFamily = FontFamily.Monospace),
            labelSmall = t.labelSmall.copy(fontFamily = FontFamily.Monospace),
        )
    }
}

/** Night mode: near-black with dim reds only, to keep dark adaptation. Applies to every screen, not just the camera. */
private val Night = darkColorScheme(
    primary = Color(0xFFFF4040), onPrimary = Color(0xFF200000),
    secondary = Color(0xFFC03030), onSecondary = Color(0xFF200000),
    tertiary = Color(0xFFC03030),
    background = Color(0xFF070000), onBackground = Color(0xFFFF5050),
    surface = Color(0xFF100000), onSurface = Color(0xFFFF5050),
    surfaceVariant = Color(0xFF1C0606), onSurfaceVariant = Color(0xFFD04040),
    primaryContainer = Color(0xFF3A0808), onPrimaryContainer = Color(0xFFFF6060),
    secondaryContainer = Color(0xFF2A0606), onSecondaryContainer = Color(0xFFFF6060),
    outline = Color(0xFF902020), outlineVariant = Color(0xFF501010),
    error = Color(0xFFFF7050), onError = Color(0xFF200000),
)

@Composable
fun FieldSurveyTheme(night: Boolean = false, hudColors: Map<com.fieldsurvey.core.HudRole, Int> = emptyMap(), content: @Composable () -> Unit) {
    // Always dark: the app is used outdoors next to a camera preview, and a light settings page is jarring at night.
    HudColors.custom = hudColors
    HudColors.night = night   // set before the content composes so the HUD and the screens switch together
    NightWindow(night)
    val look = LocalSurveyLook.current
    HudColors.lookBase = look.screenBg
    MaterialTheme(colorScheme = if (night) Night else schemeFor(look), typography = typographyFor(look), content = content)
}

/** Dims the whole window and hides the system bars while night mode is on, and puts both back when it is turned off. */
@Composable
private fun NightWindow(night: Boolean) {
    val ctx = LocalContext.current
    DisposableEffect(night) {
        val w = (ctx as? android.app.Activity)?.window
        val old = w?.attributes?.screenBrightness
        // the status and navigation bars draw white icons the app can't recolour, so night mode hides them (a swipe from the edge shows them briefly)
        val bars = w?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        if (night) {
            w?.let { it.attributes = it.attributes.apply { screenBrightness = 0.05f } }
            bars?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            w?.let { it.attributes = it.attributes.apply { screenBrightness = old ?: -1f } }
            if (night) bars?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }
}
