package com.fieldsurvey.app.ui

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.BuildConfig
import com.fieldsurvey.core.StepOutcome
import com.fieldsurvey.core.TestPlan
import com.fieldsurvey.core.TestReport
import com.fieldsurvey.core.TestSession
import com.fieldsurvey.core.TestStep
import com.fieldsurvey.core.TestVerdict
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builds the single ZIP a tester sends back: verdicts, device info, the Diagnostics Camera + timing lines, and (optionally) the sensor log. */
object TestReportBundle {
    fun deviceInfo(): Map<String, String> = linkedMapOf(
        "Device" to "${Build.MANUFACTURER} ${Build.MODEL}",
        "Android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        "App" to "${BuildConfig.APP_NAME} ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
    )

    fun build(c: AppContainer, ctx: android.content.Context, session: TestSession, includeSensorLog: Boolean): ByteArray {
        val diag = DiagnosticsReport.build(c, ctx)
        val dev = deviceInfo()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            add("test_report.txt", TestReport.text(session, dev).toByteArray())
            add("test_report.json", TestReport.json(session, dev).toByteArray())
            add("diagnostics.txt", diag.toByteArray())
            add("camera_section.txt", TestReport.section(diag, "Camera").toByteArray())
            add("timing_lines.txt", TestReport.timingLines(diag).joinToString("\n").toByteArray())
            if (includeSensorLog) {
                c.recorder.flush()   // the file on disk is complete; recording carries on
                c.recorder.logFile?.let { f ->
                    zip.putNextEntry(ZipEntry("sensor_log.csv")); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }
}

@Composable
fun TestModeScreen(c: AppContainer, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf(c.fieldTests.session()) }
    val recording by c.recorder.recording.collectAsStateWithLifecycle()
    var includeLog by remember { mutableStateOf(true) }
    var confirmReset by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var logTick by remember { mutableStateOf(0) }   // bumps after deleting the log so its size line re-reads the file
    fun toast(m: String) = Toast.makeText(ctx, m, Toast.LENGTH_LONG).show()

    fun save(o: StepOutcome) {
        val before = session.verdict(o.id)
        session = c.fieldTests.record(o)
        if (o.verdict != before && o.verdict != TestVerdict.PENDING) c.recorder.event("step ${o.id} ${o.verdict.name}")
    }

    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            val err = withContext(Dispatchers.IO) {
                try { c.exporter.writeBytes(uri, TestReportBundle.build(c, ctx, session, includeLog)); null } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
            }
            busy = false
            toast(if (err == null) "Test report saved" else "Save failed: $err")
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onBack, modifier = Modifier.testTag("test_back")) { Text("‹ Back") }
                Column(Modifier.weight(1f)) {
                    Text("Hardware test", style = MaterialTheme.typography.titleMedium)
                    Text("${session.done()} of ${TestPlan.steps.size} done · ${session.count(TestVerdict.PASS)} pass · ${session.count(TestVerdict.FAIL)} fail · ${session.count(TestVerdict.SKIP)} skipped",
                        fontSize = 12.sp, modifier = Modifier.testTag("test_progress"))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Record sensors during the test", fontSize = 14.sp)
                    Text(if (recording) "Recording (${c.recorder.sizeBytes / 1024} KB). The log contains your GPS track." else "Off. Turn on to let the developer replay what the compass and GPS did.", fontSize = 11.sp)
                }
                Switch(recording, { on -> if (on) c.recorder.start() else c.recorder.stop() }, modifier = Modifier.testTag("test_record_switch"))
            }
            HorizontalDivider()
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (g in TestPlan.groups()) {
                    item(key = "h_$g") {
                        Text(g, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
                    }
                    items(TestPlan.stepsIn(g), key = { it.id }) { step -> StepCard(step, session, ::save) }
                }
                item(key = "export") {
                    Column(Modifier.padding(top = 12.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        HorizontalDivider()
                        Text("Send the results back", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Text("One ZIP with your answers, the Diagnostics camera section, the capture timing lines and (optional) the sensor log. Photos are not included.", fontSize = 12.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(includeLog, { includeLog = it })
                            Text("Include the sensor log (contains your GPS track)", fontSize = 13.sp)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button({ saveZip.launch("FieldSurvey_test_report.zip") }, enabled = !busy, modifier = Modifier.testTag("test_save")) { Text("Save report ZIP") }
                            Button({
                                scope.launch {
                                    busy = true
                                    val r = withContext(Dispatchers.IO) {
                                        runCatching { c.exporter.shareBytesIntent("FieldSurvey_test_report.zip", "application/zip", TestReportBundle.build(c, ctx, session, includeLog), "Share test report") }
                                    }
                                    busy = false
                                    r.onSuccess { ctx.startActivity(it) }.onFailure { toast("Share failed: ${it.message}") }
                                }
                            }, enabled = !busy, modifier = Modifier.testTag("test_share")) { Text("Share") }
                        }
                        TextButton({ confirmReset = true }, modifier = Modifier.testTag("test_reset")) { Text("Start over (clear all answers)") }
                        if (logTick >= 0 && (c.recorder.sizeBytes > 0 || recording)) TextButton({ c.recorder.clear(); logTick++; toast("Sensor log deleted") }, modifier = Modifier.testTag("test_delete_log")) {
                            Text("Delete the sensor log (${c.recorder.sizeBytes / 1024} KB, contains your GPS track)")
                        }
                    }
                }
            }
        }
    }

    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Clear all answers?") },
        text = { Text("This removes every pass/fail/skip, note and number from this test. Photos and the sensor log are not touched.") },
        confirmButton = { TextButton({ session = c.fieldTests.reset(); confirmReset = false }) { Text("Clear") } },
        dismissButton = { TextButton({ confirmReset = false }) { Text("Cancel") } },
    )
}

@Composable
private fun StepCard(step: TestStep, session: TestSession, save: (StepOutcome) -> Unit) {
    val o = session.outcomes[step.id]
    val verdict = o?.verdict ?: TestVerdict.PENDING
    var note by remember(step.id, session.startedUtcIso) { mutableStateOf(o?.note ?: "") }
    var number by remember(step.id, session.startedUtcIso) { mutableStateOf(o?.number?.toString() ?: "") }
    fun commit(v: TestVerdict) = save(StepOutcome(step.id, v, note.trim(), number.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }))

    Surface(tonalElevation = 2.dp, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().testTag("step_${step.id}")) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(step.title, style = MaterialTheme.typography.titleSmall)
            Text(step.how, fontSize = 12.sp)
            Text("Expect: ${step.expected}", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(TestVerdict.PASS to "Pass", TestVerdict.FAIL to "Fail", TestVerdict.SKIP to "Skip").forEach { (v, label) ->
                    FilterChip(selected = verdict == v, onClick = { commit(if (verdict == v) TestVerdict.PENDING else v) }, label = { Text(label) },
                        modifier = Modifier.testTag("verdict_${step.id}_${v.name.lowercase()}"))
                }
            }
            step.numberLabel?.let { lbl ->
                OutlinedTextField(number, { number = it; commit(verdict) }, label = { Text(lbl, fontSize = 11.sp) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            }
            OutlinedTextField(note, { note = it; commit(verdict) }, label = { Text("Note (optional)", fontSize = 11.sp) }, modifier = Modifier.fillMaxWidth())
        }
    }
}
