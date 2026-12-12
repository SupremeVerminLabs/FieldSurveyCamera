package com.fieldsurvey.core

/** The in-app user guide (Settings → User guide) and the one-time first-run reminder. Plain text so it is tested and never out of step with the app. */
object UserGuide {
    data class Section(val title: String, val body: List<String>)

    const val FIRST_RUN_TITLE = "Welcome to Field Survey Camera"
    const val FIRST_RUN_TEXT = "Everything you can change lives in Settings (the gear on the camera screen). " +
        "Open Settings → User guide for a short tour: what the HUD shows, how photos are saved, markers, the map and the labels used for measured and calculated values. " +
        "You can read it any time."

    val sections: List<Section> = listOf(
        Section("Getting started", listOf(
            "Point the camera at what you want to record and press the shutter. The photo is saved with the phone's compass bearing, elevation angle, roll, GPS position, altitude and time, in a small sidecar file next to the JPEG and in its EXIF tags.",
            "The original photo is never changed or overlaid. A copy with the HUD burned in (a _HUD.jpg) is a separate file, made only if you ask for it in Settings → HUD.",
            "Allow Camera and Location when asked. Everything works offline; nothing is uploaded.",
        )),
        Section("What the numbers mean", listOf(
            "Values are labelled by how they were obtained. Measured means read from a sensor at the moment of the photo (compass, GPS, time). Calculated means worked out from measured values (for example the sight slope, or where the Sun is). Estimated means a best guess with stated limits (for example a target position on the ground, or a field of view the phone did not report). Stale means the value is old: a GPS fix that is more than a few seconds old is shown as last known, with its age.",
            "A missing value is shown as a dash, never filled in with a guess.",
        )),
        Section("The camera screen", listOf(
            "Top: the compass tape and the HUD text. Middle: horizon line, pitch ladder and the crosshair. Bottom: lens buttons, zoom, shutter, gallery and settings.",
            "Lens buttons switch between the phone's cameras (wide, main, telephoto) where the phone allows it. A lock icon means that lens is held; Multi-Lens lets the phone choose as you zoom.",
            "Tap to focus, long-press to lock focus. Pinch to zoom. The volume keys take a photo if enabled in Settings.",
            "Night mode (Settings → HUD) turns the whole app red and dims the screen to protect night vision.",
        )),
        Section("HUD style and which lines show", listOf(
            "Settings → HUD → HUD style picks the set of lines on the live camera screen and in saved HUD copies: Original (nothing), Minimal, Survey, Detailed or Full AR. Custom HUD styles lets you copy one and change anything, including the order of the lines.",
            "In the gallery, open a photo to change which HUD lines and graphics that one photo shows, or to reorder them (for example date first).",
            "The default HUD is kept small, about a quarter of the screen or less, so it does not hide what you are photographing.",
        )),
        Section("HUD tracking", listOf(
            "Settings → HUD tracking and extra items → HUD tracking changes how the live graphics follow the phone. It never changes what is saved with a photo.",
            "Fast: graphics follow the raw sensor every frame. Tightest in quick swings, with a little jitter when held still.",
            "Smooth (default): frame-rate tracking with light smoothing that backs off while you move.",
            "Precise: the same smooth graphics, but the bearing readout is a half-second average with a steady marker. Best for reading a bearing by eye.",
        )),
        Section("Extra HUD items", listOf(
            "All of these are off by default. Turn on only what you need; Settings shows the estimated share of the screen the HUD covers, and aims for 25% or less.",
            "Magnetic interference: warns when the compass field is abnormal (metal, vehicles, power lines), so the bearing may be wrong.",
            "GPS status: accuracy, age of the fix and satellites used / in view.",
            "Speed and heading of travel: walking speed and direction from GPS.",
            "Return to last photo / guided marker: distance, bearing and the turn needed to get back.",
            "Clock: local time and UTC.",
            "Sight slope: the slope of the line of sight, as % and degrees, calculated from the elevation angle (it is not the slope of the ground).",
            "Big level readout: large pitch and roll numbers that turn green when level, for tripod setup.",
            "Grid reference: MGRS, or UTM when MGRS is already your coordinate format.",
            "Sun and Moon bearing: where they are, as text, calculated from clock and GPS (no refraction near the horizon).",
            "HUD rate (debug): HUD frames per second and the sensor rate, to see what each tracking mode achieves on your phone.",
            "Extra items appear on the live camera screen only; saved photos and HUD copies keep their own style.",
        )),
        Section("Markers and AR spots", listOf(
            "Markers are places you save (a portal, a shaft, a survey point) and can import from KML. On the Markers screen, tap Guide next to a marker to get distance, bearing and turn guidance on the HUD.",
            "AR spots (Settings → HUD) draw markers in the camera view and on the compass tape. They are off by default.",
            "Range limits on the Markers screen hide far-away spots. A limit can apply to one marker, a group (a source, or all photo spots) or a tag. Nothing is limited until you add a rule.",
        )),
        Section("Find it again", listOf(
            "Spotted something only afterwards, in a photo? Open the photo, choose Measure › Point, tap the thing, press Estimate, then Find it again. The app saves a find marker and starts guiding to it.",
            "The camera shows the arrow and distance, and with AR spots on (Settings → HUD) a search circle drawn on the ground. The circle is the 95% area: the thing is almost certainly inside it, but its centre is only an ESTIMATE.",
            "Close in, the HUD says when you are inside the circle, and when you are within GPS error, where only the photo and landmarks can help. Tap Show the photo to put the photo over the live view with the tapped spot circled; match the rocks, trees and skyline.",
            "For a much smaller circle, take a second photo of the same thing from another spot (the further to the side, the better), then use Measure › Point, 2 photos and tap it in both.",
            "Plants grow and light changes, so the photo may not match exactly: trust the shape of the land and big landmarks more than small plants.",
        )),
        Section("Map and offline data", listOf(
            "The map works without a signal. The built-in map shows states, lakes, cities, major highways (interstates, US and state routes) and a short list of famous peaks. It is a locator, not a detailed map.",
            "For real detail import your own data under Offline data: raster imagery (MBTiles), elevation (GeoTIFF, including LiDAR bare-earth models), and KML, KMZ, GPX or GeoJSON files. The Layers button turns each on or off.",
            "Photos, their view cones, GPS tracks and markers appear on the map. Tap a photo to open it.",
        )),
        Section("GPS tracks", listOf(
            "Tracks records where you walked, in the background, with presets for how often to sample. Export as GPX, KML or KMZ. Distance and climb ignore GPS drift while you stand still.",
        )),
        Section("Calibration and accuracy", listOf(
            "Phone compasses are affected by metal and by magnets in cases. If the HUD says the compass needs calibration, move the phone in a figure of eight. Settings → Calibration lets you apply a heading offset by sighting a known bearing, or zero the elevation on a known level; raw values are always kept so a photo can be recalibrated later.",
            "Compass accuracy is a few degrees at best. Do not treat a bearing from one photo as a survey-grade measurement; repeat shots from two positions to cross-check.",
        )),
        Section("Exporting and sharing", listOf(
            "Gallery → select photos → export as CSV, KML, GeoJSON or a ZIP with the sidecar files. Each exported or archived photo carries its full survey record inside the JPEG, so that one file is enough: Gallery → ⋮ → Import photos brings it back on this or another phone. The picture itself is not re-compressed. Separate .json files are added only if you turn them on in Settings → Archive copy and export. Some apps and websites strip the data, so keep or send the original file.",
            "Settings → Diagnostics shows sensor rates, GPS state and a capabilities report you can send with a bug report.",
        )),
    )
}
