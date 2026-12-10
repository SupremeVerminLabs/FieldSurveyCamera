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
}
