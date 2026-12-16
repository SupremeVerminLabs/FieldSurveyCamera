package com.fieldsurvey.app.ui

import androidx.compose.material3.MaterialTheme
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
    MaterialTheme(colorScheme = if (night) Night else Dark, content = content)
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
