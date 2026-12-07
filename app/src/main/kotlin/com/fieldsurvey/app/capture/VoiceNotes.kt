package com.fieldsurvey.app.capture

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.SystemClock
import com.fieldsurvey.app.data.CaptureRepository
import com.fieldsurvey.app.data.CaptureStorage
import com.fieldsurvey.app.data.DiagnosticLog
import com.fieldsurvey.core.CaptureRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Voice note being recorded (for the UI). */
data class VoiceState(val recordingFor: String? = null, val startedElapsedMs: Long = 0L, val playing: String? = null)

/**
 * Short voice notes stored next to a photo as `<base>_VOICE.m4a` (AAC). Written to a .part file and renamed when complete,
 * then referenced from the photo's record. Transcription is left to post-processing (export script).
 */
class VoiceNotes(private val context: Context, private val storage: CaptureStorage, private val repository: CaptureRepository) {
    private var recorder: MediaRecorder? = null
    private var target: CaptureRecord? = null
    private var player: MediaPlayer? = null
    private val _state = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = _state

    /** Starts recording for [record]; returns an error message or null. Replaces an existing note when finished. */
    @Synchronized
    fun start(record: CaptureRecord): String? {
        if (recorder != null) return "Already recording"
        val base = repository.baseOf(record)
        val part = storage.voicePart(base)
        return try {
            val r = MediaRecorder(context).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64_000); setAudioSamplingRate(44_100)
                setMaxDuration(5 * 60 * 1000)
                setOutputFile(part.path)
                prepare(); start()
            }
            recorder = r; target = record
            _state.value = _state.value.copy(recordingFor = base, startedElapsedMs = SystemClock.elapsedRealtime())
            null
        } catch (e: Exception) {
            part.delete(); "Could not start recording: ${e.message}"
        }
    }

    /** Stops and attaches the note; returns a message for the user. */
    suspend fun stop(): String {
        val r: MediaRecorder; val rec: CaptureRecord
        synchronized(this) {
            r = recorder ?: return "Not recording"
            rec = target!!
            recorder = null; target = null
        }
        _state.value = _state.value.copy(recordingFor = null)
        val base = repository.baseOf(rec)
        val ok = try { r.stop(); true } catch (e: RuntimeException) { false } finally { r.release() }
        val part = storage.voicePart(base)
        if (!ok || !part.exists() || part.length() == 0L) { part.delete(); return "Voice note too short; nothing saved" }
        val final = storage.voice(base)
        if (final.exists()) final.delete()
        if (!part.renameTo(final)) return "Could not save the voice note file"
        return try {
            val current = repository.find(rec.captureId) ?: rec
            repository.save(current.copy(user = current.user.copy(voiceNoteFile = final.name)))
            "Voice note saved for ${rec.originalFilename}"
        } catch (e: Exception) {
            DiagnosticLog.add("Voice note record update failed: ${e.message}")
            "Voice file saved, but the record could not be updated: ${e.message}"
        }
    }

    fun play(record: CaptureRecord): String? {
        stopPlayback()
        val f = storage.voice(repository.baseOf(record)).takeIf { it.exists() } ?: return "No voice note file"
        return try {
            player = MediaPlayer().apply {
                setDataSource(f.path); prepare(); start()
                setOnCompletionListener { stopPlayback() }
            }
            _state.value = _state.value.copy(playing = record.captureId); null
        } catch (e: Exception) { "Playback failed: ${e.message}" }
    }

    fun stopPlayback() { player?.release(); player = null; _state.value = _state.value.copy(playing = null) }
}
