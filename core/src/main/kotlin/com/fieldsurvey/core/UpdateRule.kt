package com.fieldsurvey.core

/** The rule for whether a downloaded APK may be installed over this app. Kept here, away from Android, so it is unit-tested. */
object UpdateRule {
    /** null if the APK can be installed, else the reason it cannot. Signer sets are SHA-256 digests of the signing certificates. */
    fun refusal(apkPackage: String, appPackage: String, apkSigners: Set<String>, appSigners: Set<String>,
                apkCode: Long, installedCode: Long, announcedCode: Int?): String? {
        if (apkPackage != appPackage) return "APK is for $apkPackage, not $appPackage"
        if (apkSigners.isEmpty() || apkSigners != appSigners) return "The new build is signed with a different key than the installed app, so Android will refuse it. " +
            "This happens until the release key is set up in GitHub (see docs/BUILDING.md); one uninstall + install is then needed " +
            "(export or archive your photos first: uninstalling deletes app-private photos)."
        if (apkCode <= installedCode) return "The download is not newer than the installed version"
        if (announcedCode != null && apkCode != announcedCode.toLong()) return "Downloaded build $apkCode does not match the announced build $announcedCode; try again"
        return null
    }

    /** Session id meaning "no install started by this run of the app" (also what Android sends when a status has no id). */
    const val NO_SESSION = -1

    /**
     * Whether an installer status belongs to the install the user is waiting for. [currentSession] is the session this run of
     * the app started ([NO_SESSION] while none has been, or after the app was restarted). Statuses for other sessions (ones the
     * app just abandoned) are ignored, so an "aborted" for a stale session is never shown as the result of the new install.
     * With no known session, only a request to show the install prompt for a session that is still open is accepted.
     */
    fun acceptsInstallerStatus(statusSession: Int, currentSession: Int, asksForUser: Boolean, sessionStillOpen: Boolean): Boolean =
        if (currentSession != NO_SESSION) statusSession == NO_SESSION || statusSession == currentSession
        else asksForUser && sessionStillOpen
}
