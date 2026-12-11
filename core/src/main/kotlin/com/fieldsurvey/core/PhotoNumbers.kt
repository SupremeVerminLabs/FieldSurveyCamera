package com.fieldsurvey.core

/**
 * Photo numbers within a project (P-001, P-002 ...), so field sketches, notes, map labels and survey PDFs can refer to the
 * same photo. A number is given once, at capture, and kept: deleting a photo leaves a gap rather than renumbering the rest.
 * Photos with no project share one "no project" sequence.
 */
object PhotoNumbers {
    /** "P-007"; three digits minimum, more when needed (P-1234). */
    fun label(n: Int?): String? = n?.takeIf { it > 0 }?.let { "P-" + it.toString().padStart(3, '0') }

    fun label(r: CaptureRecord): String? = label(r.user.photoNumber)

    /** Projects compare trimmed and case-insensitively, so "Bottle Hill" and "bottle hill " share one sequence. */
    fun projectKey(project: String?): String = project?.trim()?.lowercase() ?: ""

    /** Next free number for [project]: one more than the highest number already used there (1 for a new project). */
    fun next(records: Collection<CaptureRecord>, project: String?): Int {
        val key = projectKey(project)
        return (records.filter { projectKey(it.user.project) == key }.mapNotNull { it.user.photoNumber }.maxOrNull() ?: 0) + 1
    }

    /**
     * Numbers for photos that have none (taken before numbering existed): in time order within each project, continuing after
     * the highest number already used there. Returns only the records that changed; numbered photos are never touched.
     */
    fun fillMissing(records: Collection<CaptureRecord>): List<CaptureRecord> =
        records.groupBy { projectKey(it.user.project) }.flatMap { (_, group) ->
            var n = group.mapNotNull { it.user.photoNumber }.maxOrNull() ?: 0
            group.filter { it.user.photoNumber == null }
                .sortedWith(compareBy<CaptureRecord> { it.time.epochMs }.thenBy { it.originalFilename })
                .map { r -> n += 1; r.copy(user = r.user.copy(photoNumber = n)) }
        }

    /** Numbers used more than once inside one project (possible after moving a photo to another project), for a warning. */
    fun duplicates(records: Collection<CaptureRecord>): Map<String, List<Int>> =
        records.filter { it.user.photoNumber != null }.groupBy { projectKey(it.user.project) }
            .mapValues { (_, g) -> g.groupingBy { it.user.photoNumber!! }.eachCount().filter { it.value > 1 }.keys.sorted() }
            .filterValues { it.isNotEmpty() }

    /** "P-007 Adit portal", "P-007", "Adit portal" or the file name: the short name used on map labels and lists. */
    fun displayName(r: CaptureRecord): String {
        val t = r.user.title?.takeIf { it.isNotBlank() }
        val n = label(r)
        return when {
            n != null && t != null -> "$n $t"
            n != null -> n
            t != null -> t
            else -> r.originalFilename
        }
    }
}
