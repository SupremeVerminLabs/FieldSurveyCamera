package com.fieldsurvey.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

class InvalidRecordException(message: String, cause: Throwable? = null) : Exception(message, cause)
class UnsupportedSchemaException(val found: Int, val supported: Int) : Exception("Record schema_version $found is newer than supported $supported")

/** Hand-written JSON mapping: stable key order, explicit nulls, no non-finite numbers, unknown fields ignored on read. */
object CaptureJson {
    private val pretty = Json { prettyPrint = true }

    fun encode(r: CaptureRecord): String = pretty.encodeToString(JsonElement.serializer(), toJson(r))

    fun decode(text: String): CaptureRecord {
        val el = try { Json.parseToJsonElement(text) } catch (e: IllegalArgumentException) { throw InvalidRecordException("Not valid JSON: ${e.message}", e) }
        val obj = el as? JsonObject ?: throw InvalidRecordException("Top-level JSON value must be an object")
        return fromJson(obj)
    }

    // ---------- write ----------
    private fun d(v: Double?): JsonElement = if (v == null || v.isNaN() || v.isInfinite()) JsonNull else JsonPrimitive(v)
    private fun i(v: Int?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
    private fun l(v: Long?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
    private fun s(v: String?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
    private fun b(v: Boolean?): JsonElement = if (v == null) JsonNull else JsonPrimitive(v)
    private fun lst(v: List<Double>?): JsonElement = if (v == null) JsonNull else JsonArray(v.map { d(it) })
    private fun lc(v: String): JsonElement = JsonPrimitive(v.lowercase())
    private fun obj(vararg p: Pair<String, JsonElement>) = JsonObject(linkedMapOf(*p))

    fun toJson(r: CaptureRecord): JsonObject = obj(
        "schema_version" to i(r.schemaVersion),
        "capture_id" to s(r.captureId),
        "app" to obj("name" to s(r.app.name), "version" to s(r.app.version), "build" to i(r.app.build)),
        "original_filename" to s(r.originalFilename),
        "time" to obj("local_iso" to s(r.time.localIso), "utc_iso" to s(r.time.utcIso), "timezone_id" to s(r.time.timezoneId),
            "utc_offset" to s(r.time.utcOffset), "epoch_ms" to l(r.time.epochMs)),
        "location" to obj("status" to s(r.location.status), "latitude" to d(r.location.latitude), "longitude" to d(r.location.longitude),
            "altitude_m" to d(r.location.altitudeM), "horizontal_accuracy_m" to d(r.location.horizontalAccuracyM),
            "vertical_accuracy_m" to d(r.location.verticalAccuracyM), "provider" to s(r.location.provider),
            "fix_utc_iso" to s(r.location.fixUtcIso), "fix_age_ms" to l(r.location.fixAgeMs), "is_last_known" to b(r.location.isLastKnown),
            "altitude_msl_m" to d(r.location.altitudeMslM), "altitude_msl_accuracy_m" to d(r.location.altitudeMslAccuracyM),
            "is_mock" to (r.location.isMock?.let { JsonPrimitive(it) } ?: JsonNull), "satellites_used" to i(r.location.satellitesUsed), "satellites_in_view" to i(r.location.satellitesInView)),
        "orientation" to obj(
            "magnetic_bearing_raw_deg" to d(r.orientation.magneticBearingRawDeg), "true_bearing_raw_deg" to d(r.orientation.trueBearingRawDeg),
            "magnetic_bearing_corrected_deg" to d(r.orientation.magneticBearingCorrectedDeg), "true_bearing_corrected_deg" to d(r.orientation.trueBearingCorrectedDeg),
            "bearing_status" to lc(r.orientation.bearingStatus),
            "declination_deg" to d(r.orientation.declinationDeg), "declination_source" to s(r.orientation.declinationSource),
            "elevation_raw_deg" to d(r.orientation.elevationRawDeg), "elevation_corrected_deg" to d(r.orientation.elevationCorrectedDeg),
            "roll_raw_deg" to d(r.orientation.rollRawDeg), "roll_corrected_deg" to d(r.orientation.rollCorrectedDeg),
            "display_rotation_deg" to i(r.orientation.displayRotationDeg),
            "quaternion_wxyz" to lst(r.orientation.quaternionWxyz), "rotation_matrix_row_major" to lst(r.orientation.rotationMatrixRowMajor),
            "sensor_type" to s(r.orientation.sensorType), "sensor_accuracy" to i(r.orientation.sensorAccuracy),
            "sensor_accuracy_label" to s(r.orientation.sensorAccuracyLabel), "timing_uncertainty_ms" to d(r.orientation.timingUncertaintyMs),
            "magnetic_environment" to (r.orientation.magnetic?.let { m -> obj(
                "field_ut" to d(m.fieldUt), "reading_age_ms" to (m.readingAgeMs?.let { JsonPrimitive(it) } ?: JsonNull),
                "expected_ut" to d(m.expectedUt), "expected_source" to s(m.expectedSource),
                "deviation_ut" to d(m.deviationUt), "deviation_pct" to d(m.deviationPct), "band" to s(m.band.name)) } ?: JsonNull)),
        "calibration" to obj(
            "offsets_deg" to offsets(r.calibration.offsets), "offsets_at_capture_deg" to offsets(r.calibration.offsetsAtCapture),
            "modified_after_capture" to b(r.calibration.modifiedAfterCapture)).let { c ->
            // written only when known, so records without an epoch are byte-identical to before
            r.calibration.epochIdAtCapture?.let { JsonObject(c + ("epoch_id_at_capture" to JsonPrimitive(it))) } ?: c
        },
        "timing" to obj("sync_method" to s(r.timing.syncMethod), "sync_note" to s(r.timing.syncNote),
            "press_elapsed_ns" to l(r.timing.pressElapsedNs), "camera_timestamp_ns" to l(r.timing.cameraTimestampNs),
            "exposure_time_ns" to l(r.timing.exposureTimeNs), "target_ns" to l(r.timing.targetNs),
            "camera_timestamp_source" to s(r.timing.cameraTimestampSource), "timestamp_compatible" to b(r.timing.timestampCompatible),
            "selection_edge" to s(r.timing.selectionEdge), "interpolated" to b(r.timing.interpolated),
            "nearest_sample_offset_ms" to d(r.timing.nearestSampleOffsetMs)),
        "camera" to obj("camera_id" to s(r.camera.cameraId), "lens_facing" to s(r.camera.lensFacing), "physical_camera_id" to s(r.camera.physicalCameraId),
            "focal_length_mm" to d(r.camera.focalLengthMm), "zoom_ratio" to d(r.camera.zoomRatio), "sensor_orientation_deg" to i(r.camera.sensorOrientationDeg),
            "exposure_time_s" to d(r.camera.exposureTimeS), "iso" to i(r.camera.iso), "f_number" to d(r.camera.fNumber),
            "lens_label" to s(r.camera.lensLabel), "equivalent_focal_mm" to d(r.camera.equivalentFocalMm), "exposure_mode" to s(r.camera.exposureMode),
            "focus_mode" to s(r.camera.focusMode), "focus_distance_diopters" to d(r.camera.focusDistanceDiopters),
            "white_balance" to s(r.camera.whiteBalance), "flash_mode" to s(r.camera.flashMode), "capture_mode" to s(r.camera.captureMode),
            "horizontal_fov_deg" to d(r.camera.horizontalFovDeg), "vertical_fov_deg" to d(r.camera.verticalFovDeg)).let { cam ->
            // written only when known, so records without it are unchanged
            r.camera.optics?.let { JsonObject(cam + ("optics" to OpticsJson.encode(it))) } ?: cam
        },
        "image" to obj("width_px" to i(r.image.widthPx), "height_px" to i(r.image.heightPx), "exif_orientation" to i(r.image.exifOrientation),
            "upright_width_px" to i(r.image.uprightWidthPx), "upright_height_px" to i(r.image.uprightHeightPx),
            "size_bytes" to l(r.image.sizeBytes), "requested_resolution" to s(r.image.requestedResolution), "mime" to s("image/jpeg")),
        "validity" to obj("location" to lc(r.validity.location), "bearing" to lc(r.validity.bearing), "elevation" to lc(r.validity.elevation),
            "roll" to lc(r.validity.roll), "true_bearing" to lc(r.validity.trueBearing)),
        "user" to obj("title" to s(r.user.title), "notes" to s(r.user.notes), "project" to s(r.user.project),
            "tags" to JsonArray(r.user.tags.map { JsonPrimitive(it) }), "voice_note_file" to s(r.user.voiceNoteFile),
            "group" to s(r.user.group), "group_angle_deg" to d(r.user.groupAngleDeg)).let { u ->
            // written only when set, so records without a custom order are byte-identical to before
            val withOrder = r.user.hudOrder?.let { h -> JsonObject(u + ("hud_order" to JsonArray(h.map { JsonPrimitive(it.name) }))) } ?: u
            r.user.hudElements?.let { e -> JsonObject(withOrder + ("hud_elements" to JsonArray(HudElement.values().filter { it in e }.map { JsonPrimitive(it.name) }))) } ?: withOrder
        }.let { v ->
            // written only when set, so photos with no feature are byte-identical to before
            if (r.user.featureId == null) v else JsonObject(v + ("feature_id" to JsonPrimitive(r.user.featureId)) + ("feature_name" to s(r.user.featureName)))
        }.let { v ->
            // survey info and photo number: written only when set, so older records stay byte-identical
            val extra = listOfNotNull(
                r.user.photoNumber?.let { "photo_number" to JsonPrimitive(it) },
                r.user.surveyor?.let { "surveyor" to JsonPrimitive(it) },
                r.user.organization?.let { "organization" to JsonPrimitive(it) },
                r.user.jobNumber?.let { "job_number" to JsonPrimitive(it) },
            )
            if (extra.isEmpty()) v else JsonObject(v + extra)
        },
        "target_estimate" to (r.target?.let { target(it) } ?: JsonNull),
        "point_estimates" to JsonArray(r.points.map { target(it) }),
        "repeat_of" to (r.repeat?.let { repeat(it) } ?: JsonNull),
    ).let { m ->
        // written only when present, so photos without them are byte-identical to before
        var out = m
        r.device?.let { out = JsonObject(out + ("device" to DeviceJson.encode(it))) }
        if (r.heights.isNotEmpty()) out = JsonObject(out + ("height_estimates" to HeightJson.encode(r.heights)))
        if (r.twoSpotHeights.isNotEmpty()) out = JsonObject(out + ("two_spot_height_estimates" to TwoSpotJson.encode(r.twoSpotHeights)))
        out
    }

    private fun repeat(x: RepeatSection) = obj("reference_capture_id" to s(x.referenceCaptureId), "reference_filename" to s(x.referenceFilename),
        "reference_utc_iso" to s(x.referenceUtcIso), "alignment_method" to s(x.alignmentMethod),
        "bearing_delta_deg" to d(x.bearingDeltaDeg), "bearing_reference" to s(x.bearingReference),
        "elevation_delta_deg" to d(x.elevationDeltaDeg), "roll_delta_deg" to d(x.rollDeltaDeg),
        "horizontal_offset_m" to d(x.horizontalOffsetM), "offset_bearing_deg" to d(x.offsetBearingDeg),
        "offset_uncertainty_m" to d(x.offsetUncertaintyM), "equivalent_focal_delta_mm" to d(x.equivalentFocalDeltaMm))

    private fun readRepeat(x: JsonObject): RepeatSection? {
        val id = x.str("reference_capture_id") ?: return null
        return RepeatSection(id, x.str("reference_filename") ?: "", x.str("reference_utc_iso"), x.str("alignment_method") ?: RepeatPhoto.METHOD_VISUAL,
            x.dbl("bearing_delta_deg"), x.str("bearing_reference"), x.dbl("elevation_delta_deg"), x.dbl("roll_delta_deg"),
            x.dbl("horizontal_offset_m"), x.dbl("offset_bearing_deg"), x.dbl("offset_uncertainty_m"), x.dbl("equivalent_focal_delta_mm"))
    }

    private fun target(t: TargetEstimate) = obj("method" to s(t.method.name.lowercase()), "latitude" to d(t.latitude), "longitude" to d(t.longitude),
        "altitude_msl_m" to d(t.altitudeMslM), "slant_range_m" to d(t.slantRangeM), "horizontal_range_m" to d(t.horizontalRangeM),
        "uncertainty_m" to d(t.uncertaintyM), "note" to s(t.note), "computed_utc_iso" to s(t.computedUtcIso),
        "label" to s(t.label), "pixel_u" to d(t.pixelU), "pixel_v" to d(t.pixelV), "status" to s("estimated"))

    private fun readTarget(t: JsonObject): TargetEstimate? {
        val m = TargetMethodId.values().firstOrNull { it.name.equals(t.str("method"), ignoreCase = true) }
        val la = t.dbl("latitude"); val lo = t.dbl("longitude")
        if (m == null || la == null || lo == null) return null
        return TargetEstimate(m, la, lo, t.dbl("altitude_msl_m"), t.dbl("slant_range_m") ?: 0.0, t.dbl("horizontal_range_m") ?: 0.0,
            t.dbl("uncertainty_m") ?: 0.0, t.str("note") ?: "", t.str("computed_utc_iso"), t.str("label"), t.dbl("pixel_u"), t.dbl("pixel_v"))
    }

    private fun offsets(o: CalibrationOffsets) = obj("heading" to d(o.headingDeg), "elevation" to d(o.elevationDeg), "roll" to d(o.rollDeg))

    // ---------- read ----------
    private fun readMagnetic(ori: JsonObject): MagneticEnvironment? {
        val m = ori["magnetic_environment"] as? JsonObject ?: return null
        val band = m.str("band")?.let { n -> MagneticBand.values().firstOrNull { it.name == n } } ?: MagneticBand.NOT_MEASURED
        return MagneticEnvironment(m.dbl("field_ut"), m.lng("reading_age_ms"), m.dbl("expected_ut"), m.str("expected_source"),
            m.dbl("deviation_ut"), m.dbl("deviation_pct"), band)
    }

    private fun JsonObject.o(k: String): JsonObject = (this[k] as? JsonObject) ?: JsonObject(emptyMap())
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.dbl(k: String): Double? = (this[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.contentOrNull?.let { it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt() }
    private fun JsonObject.lng(k: String): Long? = (this[k] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
    private fun JsonObject.bool(k: String): Boolean? = (this[k] as? JsonPrimitive)?.booleanOrNull
    /** A damaged list (a non-number inside) is dropped as a whole rather than failing the record. */
    private fun JsonObject.list(k: String): List<Double>? = (this[k] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull() ?: return null }
    private fun readOffsets(o: JsonObject) = CalibrationOffsets(o.dbl("heading") ?: 0.0, o.dbl("elevation") ?: 0.0, o.dbl("roll") ?: 0.0)
    private fun JsonObject.up(k: String): String? = str(k)?.uppercase()

    fun fromJson(j: JsonObject): CaptureRecord {
        val version = j.int("schema_version") ?: throw InvalidRecordException("Missing schema_version")
        if (version > CaptureRecord.SCHEMA_VERSION) throw UnsupportedSchemaException(version, CaptureRecord.SCHEMA_VERSION)
        val id = j.str("capture_id") ?: throw InvalidRecordException("Missing capture_id")
        val file = j.str("original_filename") ?: throw InvalidRecordException("Missing original_filename")
        try {
            val a = j.o("app"); val t = j.o("time"); val loc = j.o("location"); val ori = j.o("orientation"); val cal = j.o("calibration")
            val tm = j.o("timing"); val cam = j.o("camera"); val img = j.o("image"); val v = j.o("validity"); val u = j.o("user")
            val atCap = readOffsets(cal.o("offsets_at_capture_deg"))
            return CaptureRecord(
                schemaVersion = version, captureId = id,
                app = AppInfo(a.str("name") ?: "", a.str("version") ?: "", a.int("build") ?: 0),
                originalFilename = file,
                time = TimeSection(t.str("local_iso") ?: "", t.str("utc_iso") ?: "", t.str("timezone_id") ?: "", t.str("utc_offset") ?: "", t.lng("epoch_ms") ?: 0L),
                location = LocationSection(loc.str("status") ?: "none", loc.dbl("latitude"), loc.dbl("longitude"), loc.dbl("altitude_m"),
                    loc.dbl("horizontal_accuracy_m"), loc.dbl("vertical_accuracy_m"), loc.str("provider"), loc.str("fix_utc_iso"), loc.lng("fix_age_ms"),
                    loc.bool("is_last_known") ?: false, loc.dbl("altitude_msl_m"), loc.dbl("altitude_msl_accuracy_m"),
                    loc.bool("is_mock"), loc.int("satellites_used"), loc.int("satellites_in_view")),
                orientation = OrientationSection(
                    ori.dbl("magnetic_bearing_raw_deg"), ori.dbl("true_bearing_raw_deg"),
                    ori.dbl("magnetic_bearing_corrected_deg"), ori.dbl("true_bearing_corrected_deg"),
                    ori.up("bearing_status") ?: BearingStatus.UNAVAILABLE.name,
                    ori.dbl("declination_deg"), ori.str("declination_source"),
                    ori.dbl("elevation_raw_deg"), ori.dbl("elevation_corrected_deg"), ori.dbl("roll_raw_deg"), ori.dbl("roll_corrected_deg"),
                    ori.int("display_rotation_deg"), ori.list("quaternion_wxyz"), ori.list("rotation_matrix_row_major"),
                    ori.str("sensor_type"), ori.int("sensor_accuracy"), ori.str("sensor_accuracy_label"), ori.dbl("timing_uncertainty_ms"),
                    readMagnetic(ori)),
                calibration = CalibrationSection(readOffsets(cal.o("offsets_deg")), atCap, cal.bool("modified_after_capture") ?: false,
                    cal.str("epoch_id_at_capture")?.takeIf { it.isNotBlank() }),
                timing = TimingSection(tm.str("sync_method") ?: "", tm.str("sync_note") ?: "", tm.lng("press_elapsed_ns"), tm.lng("camera_timestamp_ns"),
                    tm.lng("exposure_time_ns"), tm.lng("target_ns"), tm.str("camera_timestamp_source"), tm.bool("timestamp_compatible"),
                    tm.str("selection_edge"), tm.bool("interpolated"), tm.dbl("nearest_sample_offset_ms")),
                camera = CameraSection(cam.str("camera_id"), cam.str("lens_facing"), cam.str("physical_camera_id"), cam.dbl("focal_length_mm"),
                    cam.dbl("zoom_ratio"), cam.int("sensor_orientation_deg"), cam.dbl("exposure_time_s"), cam.int("iso"), cam.dbl("f_number"),
                    cam.str("lens_label"), cam.dbl("equivalent_focal_mm"), cam.str("exposure_mode"), cam.str("focus_mode"), cam.dbl("focus_distance_diopters"),
                    cam.str("white_balance"), cam.str("flash_mode"), cam.str("capture_mode"), cam.dbl("horizontal_fov_deg"), cam.dbl("vertical_fov_deg"), OpticsJson.decode(cam["optics"])),
                image = ImageSection(img.int("width_px") ?: 0, img.int("height_px") ?: 0, img.int("exif_orientation") ?: 1, img.lng("size_bytes"), img.str("requested_resolution")),
                validity = ValiditySection(v.up("location") ?: "UNAVAILABLE", v.up("bearing") ?: "UNAVAILABLE", v.up("elevation") ?: "UNAVAILABLE",
                    v.up("roll") ?: "UNAVAILABLE", v.up("true_bearing") ?: "UNAVAILABLE"),
                user = UserSection(u.str("title"), u.str("notes"), u.str("project"),
                    (u["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList(), u.str("voice_note_file"), u.str("group"), u.dbl("group_angle_deg"),
                    (u["hud_order"] as? JsonArray)?.let { a -> HudOrder.parse(a.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }) },
                    (u["hud_elements"] as? JsonArray)?.let { a -> HudElements.parse(a.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }) },
                    u.str("feature_id")?.takeIf { it.isNotBlank() }, u.str("feature_name"),
                    u.int("photo_number")?.takeIf { it > 0 }, u.str("surveyor")?.takeIf { it.isNotBlank() },
                    u.str("organization")?.takeIf { it.isNotBlank() }, u.str("job_number")?.takeIf { it.isNotBlank() }),
                target = (j["target_estimate"] as? JsonObject)?.let { readTarget(it) },
                points = (j["point_estimates"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { o -> readTarget(o) } } ?: emptyList(),
                repeat = (j["repeat_of"] as? JsonObject)?.let { readRepeat(it) },
                device = (j["device"] as? JsonObject)?.let { DeviceJson.decode(it) },
                heights = HeightJson.decode(j["height_estimates"]),
                twoSpotHeights = TwoSpotJson.decode(j["two_spot_height_estimates"]),
            )
        } catch (e: RuntimeException) {
            throw InvalidRecordException("Malformed record: ${e.message}", e)
        }
    }
}
