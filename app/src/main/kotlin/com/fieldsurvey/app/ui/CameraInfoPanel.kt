package com.fieldsurvey.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.CameraInfoText

/** Compact camera information with an expandable full record. */
@Composable
fun CameraInfoPanel(r: CaptureRecord) {
    var open by remember(r.captureId) { mutableStateOf(false) }
    Column {
        Text("Camera and lens", style = MaterialTheme.typography.titleSmall)
        CameraInfoText.summary(r).forEach { Text(it, fontSize = 13.sp) }
        TextButton({ open = !open }, modifier = Modifier.testTag("camera_info_more")) { Text(if (open) "Hide lens details" else "Show lens details") }
        if (open) CameraInfoText.details(r).forEach { Text(it, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
        Text("Field of view comes from camera metadata and is not survey-grade without independent calibration.", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
    }
}
