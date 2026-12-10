package com.fieldsurvey.app.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.fieldsurvey.app.AppContainer
import com.fieldsurvey.app.export.ExportKind
import com.fieldsurvey.core.CaptureRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExportActions(
    val share: (ExportKind, List<CaptureRecord>, Boolean) -> Unit,
    val saveAs: (ExportKind, List<CaptureRecord>, Boolean) -> Unit,
)

private data class PendingExport(val kind: ExportKind, val records: List<CaptureRecord>, val includeOverlays: Boolean)

/** Share sheet and "Save as…" (Storage Access Framework) for every export kind. Work runs off the main thread. */
@Composable
fun rememberExportActions(c: AppContainer): ExportActions {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<PendingExport?>(null) }

    fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()

    val launchers = ExportKind.values().associateWith { kind ->
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(kind.mime)) { uri ->
            val p = pending; pending = null
            if (uri != null && p != null) {
                scope.launch {
                    val err = withContext(Dispatchers.IO) {
                        try { c.exporter.writeToUri(uri, p.kind, p.records, p.includeOverlays); null } catch (e: Exception) { e.message ?: e.javaClass.simpleName }
                    }
                    toast(if (err == null) "Saved ${p.kind.label}" else "Export failed: $err")
                }
            }
        }
    }

    return ExportActions(
        share = { kind, records, overlays ->
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatchingCancellable { c.exporter.shareIntent(kind, records, overlays) } }
                result.onSuccess { ctx.startActivity(it) }.onFailure { toast("Share failed: ${it.message}") }
            }
        },
        saveAs = { kind, records, overlays ->
            if (records.isEmpty()) toast("Nothing selected")
            else {
                pending = PendingExport(kind, records, overlays)
                launchers.getValue(kind).launch(c.exporter.suggestedName(kind, records))
            }
        },
    )
}
