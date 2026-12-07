package com.fieldsurvey.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color(0xFFFFE066), onPrimary = Color(0xFF1B2A1F),
    secondary = Color(0xFF9BD6A8), background = Color(0xFF101510), surface = Color(0xFF181F18),
    onBackground = Color(0xFFE8EDE8), onSurface = Color(0xFFE8EDE8), error = Color(0xFFFF8A80),
)
private val Light = lightColorScheme(primary = Color(0xFF5C4B00), secondary = Color(0xFF2F6B3D))

@Composable
fun FieldSurveyTheme(content: @Composable () -> Unit) {
    // Always dark: the app is used outdoors next to a camera preview, and a light settings page is jarring at night.
    MaterialTheme(colorScheme = Dark, content = content)
}
