package com.fieldsurvey.app.overlay

import com.fieldsurvey.app.capture.ExifWriter
import com.fieldsurvey.app.data.CaptureStorage
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.CaptureRecord
import com.fieldsurvey.core.OverlayConfig
import com.fieldsurvey.core.OverlayExtras
import java.io.FileOutputStream

/** Renders `<base>_HUD.jpg` next to the original. Never modifies the original or its sidecar. */
class OverlayService(private val storage: CaptureStorage, private val appLabel: String) {
    /** Markers and range limits for AR pins in saved copies; set by AppContainer. */
    var extras: () -> OverlayExtras = { OverlayExtras() }

    fun render(base: String, record: CaptureRecord, config: OverlayConfig, jpegQuality: Int = 95): OverlayOutcome {
        if (com.fieldsurvey.core.HudElements.effective(record, config).isOriginal) return OverlayOutcome.Failed("Nothing is switched on for this photo's HUD, so there is no overlay to render")
        val original = storage.original(base)
        if (!original.exists()) return OverlayOutcome.Failed("Original image is missing")
        val part = storage.overlayPart(base)
        var outcome: OverlayOutcome = OverlayOutcome.Failed("not run")
        try {
            FileOutputStream(part).use { out ->
                outcome = OverlayRenderer.renderFull(original, record, config, jpegQuality, out, extras())
                if (outcome is OverlayOutcome.Ok) out.fd.sync()
            }
        } catch (e: java.io.IOException) {
            outcome = OverlayOutcome.Failed("I/O error: ${e.message}")
        }
        if (outcome !is OverlayOutcome.Ok) { part.delete(); DiagnosticLog.add("Overlay failed for $base: ${(outcome as OverlayOutcome.Failed).message}"); return outcome }
        // The pixels are already upright, so the derived copy carries orientation = 1 plus the same time/GPS tags.
        try { ExifWriter.write(part.path, record, "$appLabel (overlay copy)", 1) } catch (e: Exception) { DiagnosticLog.add("Overlay EXIF failed for $base: ${e.message}") }
        return try {
            storage.commitOverlay(base)
            OverlayOutcome.Ok(storage.overlay(base).length())
        } catch (e: java.io.IOException) {
            part.delete(); OverlayOutcome.Failed("Could not finalize overlay: ${e.message}")
        }
    }
}
