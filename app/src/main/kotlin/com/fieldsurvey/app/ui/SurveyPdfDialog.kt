package com.fieldsurvey.app.ui

import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.export.SurveyPdfMaps
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.PdfPageSize
import com.fieldsurvey.core.PhotoNumbers
import com.fieldsurvey.core.SurveyLayout
import com.fieldsurvey.core.SurveyReport
import com.fieldsurvey.core.SurveyReportCancelled
import com.fieldsurvey.core.SurveyReportOptions
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Letter in the countries that use it, A4 everywhere else. */
private fun defaultPageSize(): PdfPageSize =
    if (Locale.getDefault().country.uppercase() in setOf("US", "CA", "MX", "PH", "CL", "CO", "VE", "PR")) PdfPageSize.LETTER else PdfPageSize.A4

/**
 * Options for a survey PDF of [records] (one sheet per photo, or 2 or 6 to a page), then Share or Save. Job details start from the
 * photos and Settings; coordinate format, units and north reference follow Settings. The PDF is built off the main thread with
 * progress and Cancel; nothing about the photos is changed.
 */
@Composable
fun SurveyPdfDialog(c: AppContainer, records: List<CaptureRecord>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s = remember { c.settings.current }
    val first = remember(records) { SurveyReport.order(records).first() }
    fun pick(photo: String?, setting: String) = photo?.takeIf { it.isNotBlank() } ?: setting

    var title by remember { mutableStateOf(if (records.size == 1) "Site photo record" else "Site photo survey") }
    var project by remember { mutableStateOf(pick(first.user.project, s.project)) }
    var job by remember { mutableStateOf(pick(first.user.jobNumber, s.jobNumber)) }
    var surveyor by remember { mutableStateOf(pick(first.user.surveyor, s.surveyor)) }
    var organization by remember { mutableStateOf(pick(first.user.organization, s.organization)) }
    var siteNote by remember { mutableStateOf("") }
    var layout by remember { mutableStateOf(SurveyLayout.FULL) }
    var pageSize by remember { mutableStateOf(defaultPageSize()) }
    var cover by remember { mutableStateOf(true) }
    var signOff by remember { mutableStateOf(true) }
    var siteMap by remember { mutableStateOf(true) }
    var charts by remember { mutableStateOf(true) }
    var methods by remember { mutableStateOf(true) }
    var maps by remember { mutableStateOf(true) }

    var running by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(0) }
    val cancel = remember { AtomicBoolean(false) }
    var pending by remember { mutableStateOf<SurveyReportOptions?>(null) }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

    fun options() = SurveyReportOptions(
        title = title.trim().ifEmpty { "Site photo survey" },
        project = project.trim().ifEmpty { null }, jobNumber = job.trim().ifEmpty { null },
        surveyor = surveyor.trim().ifEmpty { null }, organization = organization.trim().ifEmpty { null },
        siteNote = siteNote.trim().ifEmpty { null },
        coordMode = s.coordinateMode, units = s.unitSystem, gradeMode = s.gradeMode, northReference = s.northReference,
        pageSize = pageSize, layout = layout, includeCover = cover, includeSignOff = signOff,
        includeSiteMap = siteMap, includeDataCharts = charts, includeMethods = methods,
        generatedLocal = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")),
        appLabel = c.appLabel,
        siteLines = { id -> c.features.features.value.firstOrNull { it.id == id }?.mineSite?.let { com.fieldsurvey.core.MineSites.lines(it, s.unitSystem) } ?: emptyList() },
    )

    val onProgress: (Int, Int) -> Boolean = { d, _ -> done = d; !cancel.get() }

    /** Runs [work] off the main thread with progress; shows the outcome. */
    fun build(work: () -> Unit, onDone: () -> Unit, onFail: () -> Unit = {}) {
        cancel.set(false); done = 0; running = true
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                try { work(); null } catch (e: SurveyReportCancelled) { "cancelled" } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                catch (e: OutOfMemoryError) { "not enough memory; try fewer photos or six to a page" }
            }
            running = false
            when (err) {
                null -> onDone()
                "cancelled" -> { onFail(); toast("Survey PDF cancelled") }
                else -> { onFail(); toast("Survey PDF failed: $err") }
            }
        }
    }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri: Uri? ->
        val o = pending; pending = null
        if (uri != null && o != null) build(
            work = { c.exporter.writeSurveyPdf(uri, records, o, onProgress, SurveyPdfMaps.extras(c, records, maps)) },
            onDone = { toast("Saved survey PDF"); onDismiss() },
            onFail = { runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, uri) } },
        )
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        properties = DialogProperties(dismissOnClickOutside = !running),
        title = { Text(if (records.size == 1) "Survey PDF of ${PhotoNumbers.displayName(records[0])}" else "Survey PDF of ${records.size} photos") },
        text = {
            if (running) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Adding photo $done of ${records.size}…", fontSize = 14.sp)
                LinearProgressIndicator(progress = { done / records.size.toFloat() }, modifier = Modifier.fillMaxWidth().testTag("survey_pdf_progress"))
            } else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Report title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(project, { project = it }, label = { Text("Project") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(job, { job = it }, label = { Text("Job number") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(surveyor, { surveyor = it }, label = { Text("Surveyor") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(organization, { organization = it }, label = { Text("Organisation") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (records.size > 1) OutlinedTextField(siteNote, { siteNote = it }, label = { Text("Site note for the cover (optional)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                Text("Layout", fontSize = 13.sp)
                SurveyLayout.values().forEach { l ->
                    Row(Modifier.fillMaxWidth().selectable(layout == l, role = Role.RadioButton) { layout = l }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(layout == l, null); Text(l.label, fontSize = 13.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Paper", fontSize = 13.sp)
                    PdfPageSize.values().forEach { p ->
                        Row(Modifier.selectable(pageSize == p, role = Role.RadioButton) { pageSize = p }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(pageSize == p, null); Text(p.label, fontSize = 13.sp)
                        }
                    }
                }
                if (records.size > 1) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(cover, { cover = it }); Text("Cover page and photo register", fontSize = 13.sp)
                    }
                    if (cover) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(siteMap, { siteMap = it }); Text("Site plan map of all photos", fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(charts, { charts = it }); Text("Data page: height, GPS accuracy and direction charts", fontSize = 13.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(methods, { methods = it }); Text("Methods and limitations page", fontSize = 13.sp)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(maps, { maps = it }); Text("Map backgrounds from imagery or terrain saved on the phone", fontSize = 13.sp)
                }
                if (layout == SurveyLayout.FULL) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(signOff, { signOff = it }); Text("Blank sign-off lines for paper", fontSize = 13.sp)
                }
                val unnumbered = records.count { it.user.photoNumber == null }
                if (unnumbered > 0) Text("$unnumbered photo(s) have no photo number yet; the gallery menu can number them.", fontSize = 12.sp)
                Text("Coordinates, units and north follow Settings. Photos are shrunk to keep the file small; originals are not changed. Maps use only what is on the phone; with nothing saved for the area they are drawn on plain paper.", fontSize = 12.sp)
            }
        },
        confirmButton = {
            if (running) TextButton({ cancel.set(true) }) { Text("Cancel") }
            else Row {
                TextButton({
                    val o = options()
                    var intent: android.content.Intent? = null
                    build(work = { intent = c.exporter.surveyPdfShareIntent(records, o, onProgress, SurveyPdfMaps.extras(c, records, maps)) }, onDone = { intent?.let { ctx.startActivity(it) }; onDismiss() })
                }, modifier = Modifier.testTag("survey_pdf_share")) { Text("Share") }
                TextButton({ val o = options(); pending = o; saver.launch(SurveyReport.fileName(records, o)) }, modifier = Modifier.testTag("survey_pdf_save")) { Text("Save as…") }
            }
        },
        dismissButton = { if (!running) TextButton(onDismiss) { Text("Close") } },
    )
}
