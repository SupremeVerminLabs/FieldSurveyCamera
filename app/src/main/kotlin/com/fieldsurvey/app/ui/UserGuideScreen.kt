package com.fieldsurvey.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fieldsurvey.core.UserGuide

/** Settings → User guide. The text lives in core ([UserGuide]) so it is unit tested. */
@Composable
fun UserGuideScreen(onBack: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onBack) { Text("Back") }
                Text("User guide", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 8.dp).testTag("user_guide"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                UserGuide.sections.forEach { s ->
                    Text(s.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                    s.body.forEach { Text(it, fontSize = 14.sp) }
                }
                Text("Field Survey Camera records what the phone's sensors report. It does not correct for local magnetic anomalies, lens distortion at the edges of the frame, or an inaccurate GPS fix: check anything important against a second source.", fontSize = 12.sp, modifier = Modifier.padding(vertical = 16.dp))
            }
        }
    }
}
