package com.fieldsurvey.core

/**
 * The text boxes on a photo's detail screen, as typed. The screen saves them automatically, so [applyTo] decides what a
 * box's text means in the record (blank = not set) and lets the screen skip a save when nothing really changed.
 */
data class PhotoTextFields(
    val title: String = "", val notes: String = "", val project: String = "",
    /** Digits only, without the "P-" prefix. */
    val photoNumber: String = "",
    val jobNumber: String = "", val surveyor: String = "", val organization: String = "",
) {
    /** The record's user section with these boxes applied. Title, notes and project keep their spacing; the survey boxes are trimmed. */
    fun applyTo(user: UserSection): UserSection = user.copy(
        title = title.takeIf { it.isNotBlank() },
        notes = notes.takeIf { it.isNotBlank() },
        project = project.takeIf { it.isNotBlank() },
        photoNumber = photoNumber.trim().toIntOrNull()?.takeIf { it > 0 },
        jobNumber = jobNumber.trim().takeIf { it.isNotEmpty() },
        surveyor = surveyor.trim().takeIf { it.isNotEmpty() },
        organization = organization.trim().takeIf { it.isNotEmpty() },
    )

    /** True when saving these boxes would change the stored record. */
    fun differsFrom(user: UserSection): Boolean = applyTo(user) != user

    companion object {
        fun of(user: UserSection) = PhotoTextFields(
            title = user.title ?: "", notes = user.notes ?: "", project = user.project ?: "",
            photoNumber = user.photoNumber?.toString() ?: "",
            jobNumber = user.jobNumber ?: "", surveyor = user.surveyor ?: "", organization = user.organization ?: "",
        )

        /** Keeps what a photo-number box may hold: up to six digits. */
        fun photoNumberInput(typed: String) = typed.filter { it.isDigit() }.take(6)
    }
}
