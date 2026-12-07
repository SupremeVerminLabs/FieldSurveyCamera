package com.fieldsurvey.core

import kotlin.math.abs

enum class SyncMethod {
    /** Orientation sampled at (camera SENSOR_TIMESTAMP + exposure/2): best available. */
    SENSOR_TIMESTAMP_MID_EXPOSURE,
    /** Orientation sampled at the camera's SENSOR_TIMESTAMP (start of exposure); exposure length unknown. */
    SENSOR_TIMESTAMP_EXPOSURE_START,
    /** Camera timestamp unusable; orientation sampled at the instant the shutter was pressed. */
    PRESS_TIME_FALLBACK,
}

data class CaptureTiming(val targetNs: Long, val method: SyncMethod, val note: String)

/**
 * Decides which instant the orientation history is sampled at for a still capture.
 * Camera SENSOR_TIMESTAMP is only comparable with SensorEvent.timestamp when the camera's
 * SENSOR_INFO_TIMESTAMP_SOURCE is REALTIME (both then use SystemClock.elapsedRealtimeNanos). We never claim exact
 * synchronisation: the chosen method and the resulting uncertainty are always recorded.
 */
object CaptureTimingPolicy {
    const val MAX_LEAD_BEFORE_PRESS_NS = 1_000_000_000L      // frame may predate the press slightly (preview/ZSL pipelines)
    const val MAX_LAG_AFTER_CALLBACK_NS = 100_000_000L       // frame cannot postdate delivery
    const val MAX_PLAUSIBLE_EXPOSURE_NS = 2_000_000_000L

    fun decide(
        pressNs: Long,
        callbackNs: Long,
        cameraTimestampNs: Long?,
        exposureTimeNs: Long?,
        cameraTimestampRealtime: Boolean,
    ): CaptureTiming {
        if (!cameraTimestampRealtime) {
            return CaptureTiming(pressNs, SyncMethod.PRESS_TIME_FALLBACK, "Camera timestamp timebase is not REALTIME; not comparable with sensor timestamps")
        }
        if (cameraTimestampNs == null) {
            return CaptureTiming(pressNs, SyncMethod.PRESS_TIME_FALLBACK, "Camera did not provide an image timestamp")
        }
        if (cameraTimestampNs < pressNs - MAX_LEAD_BEFORE_PRESS_NS || cameraTimestampNs > callbackNs + MAX_LAG_AFTER_CALLBACK_NS) {
            return CaptureTiming(pressNs, SyncMethod.PRESS_TIME_FALLBACK,
                "Camera timestamp implausible relative to shutter press (delta ${(cameraTimestampNs - pressNs) / 1_000_000L} ms)")
        }
        return if (exposureTimeNs != null && exposureTimeNs > 0 && exposureTimeNs <= MAX_PLAUSIBLE_EXPOSURE_NS) {
            CaptureTiming(cameraTimestampNs + exposureTimeNs / 2, SyncMethod.SENSOR_TIMESTAMP_MID_EXPOSURE, "Sensor timestamp + half exposure")
        } else {
            CaptureTiming(cameraTimestampNs, SyncMethod.SENSOR_TIMESTAMP_EXPOSURE_START, "Sensor timestamp (exposure time unknown or implausible)")
        }
    }
}

data class TimestampFinding(val compatible: Boolean, val deltaMs: Long?, val message: String)

/** Diagnostics: are camera timestamps plausibly in the same timebase as SystemClock.elapsedRealtimeNanos? */
object TimestampCompat {
    const val MAX_DELTA_MS = 60_000L

    fun assess(timestampSourceRealtime: Boolean, cameraTimestampNs: Long?, elapsedRealtimeNs: Long): TimestampFinding {
        if (!timestampSourceRealtime) return TimestampFinding(false, null, "SENSOR_INFO_TIMESTAMP_SOURCE is not REALTIME: camera and sensor timestamps must not be compared directly")
        if (cameraTimestampNs == null) return TimestampFinding(false, null, "No camera timestamp observed yet")
        val delta = (elapsedRealtimeNs - cameraTimestampNs) / 1_000_000L
        return if (abs(delta) <= MAX_DELTA_MS) TimestampFinding(true, delta, "REALTIME source; last camera timestamp was $delta ms before now")
        else TimestampFinding(false, delta, "Source claims REALTIME but camera timestamp differs from elapsedRealtime by $delta ms")
    }
}
