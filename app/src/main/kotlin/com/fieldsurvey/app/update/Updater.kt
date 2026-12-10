package com.fieldsurvey.app.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.fieldsurvey.app.BuildConfig
import com.fieldsurvey.app.data.DiagnosticLog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(val versionCode: Int, val versionName: String, val commit: String?, val signing: String?, val apk: String? = null)

sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data class UpToDate(val info: UpdateInfo) : UpdateCheck
    data class Failed(val message: String) : UpdateCheck
}

/**
 * Testing convenience: fetches the newest CI build from the repository's rolling "latest" GitHub release and hands it to the
 * system installer. Network is used ONLY when the user presses the button. Android itself refuses an update signed with a
 * different key, so the downloaded APK's certificate is compared with the installed one first to give a clear message.
 */
/** Download channels, each a rolling GitHub release. Alpha = every merged build (tag "latest", unchanged for older installs). */
enum class UpdateChannel(val label: String, val tag: String, val blurb: String) {
    STABLE("Stable", "stable", "builds you promoted after testing"),
    BETA("Beta", "beta", "builds promoted for wider testing"),
    ALPHA("Alpha", "latest", "every merged build, newest first; may be broken"),
}

class Updater(private val context: Context, private val channel: () -> UpdateChannel = { UpdateChannel.ALPHA }) {
    private val base get() = BuildConfig.UPDATE_BASE_URL.trimEnd('/').substringBeforeLast('/') + "/" + channel().tag

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(5) {
            val c = (u.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false; connectTimeout = 15_000; readTimeout = 30_000
                setRequestProperty("User-Agent", "FieldSurveyCamera/${BuildConfig.VERSION_NAME}")
            }
            when (c.responseCode) {
                in 300..399 -> { val loc = c.getHeaderField("Location"); c.disconnect(); u = URL(u, loc) }
                else -> return c
            }
        }
        throw java.io.IOException("Too many redirects")
    }

    fun check(): UpdateCheck = try {
        val c = open("$base/version.json")
        if (c.responseCode == 404) UpdateCheck.Failed("No ${channel().label} build has been published yet" + if (channel() != UpdateChannel.ALPHA) " (promote one in GitHub → Actions → Promote build)" else "")
        else if (c.responseCode != 200) UpdateCheck.Failed("Server answered HTTP ${c.responseCode}")
        else {
            val j = Json.parseToJsonElement(c.inputStream.bufferedReader().use { it.readText() }) as JsonObject
            val info = UpdateInfo(
                j["versionCode"]?.jsonPrimitive?.intOrNull ?: 0, j["versionName"]?.jsonPrimitive?.contentOrNull ?: "?",
                j["commit"]?.jsonPrimitive?.contentOrNull, j["signing"]?.jsonPrimitive?.contentOrNull, j["apk"]?.jsonPrimitive?.contentOrNull)
            if (info.versionCode > BuildConfig.VERSION_CODE) UpdateCheck.Available(info) else UpdateCheck.UpToDate(info)
        }
    } catch (e: Exception) { UpdateCheck.Failed("Could not check: ${e.javaClass.simpleName}: ${e.message}") }

    /** Downloads the APK; returns the file or throws with a readable message. */
    fun download(info: UpdateInfo, onProgress: (String) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, "update.apk")
        // the versioned file named by the manifest, so the APK always matches the version that was checked
        val name = info.apk?.takeIf { Regex("""^[A-Za-z0-9._-]+\.apk$""").matches(it) } ?: "FieldSurveyCamera-latest.apk"
        val c = open("$base/$name")
        if (c.responseCode != 200) throw java.io.IOException("Download failed: HTTP ${c.responseCode}")
        val total = c.contentLengthLong
        var lastReport = 0L
        c.inputStream.use { input -> out.outputStream().use { o ->
            val buf = ByteArray(64 * 1024); var done = 0L
            while (true) {
                val n = input.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n
                val now = System.nanoTime()
                if (now - lastReport > 300_000_000L) {      // a few updates per second; also shown when the server gives no length
                    lastReport = now
                    onProgress(if (total > 0) "Downloading ${(done * 100 / total)}% (${done / 1_000_000} of ${total / 1_000_000} MB)" else "Downloading ${done / 1_000_000} MB")
                }
            }
        } }
        c.disconnect()
        if (total > 0 && out.length() != total) throw java.io.IOException("Download incomplete (${out.length()} of $total bytes); try again")
        return out
    }

    private fun certs(info: PackageInfo?): Set<String> =
        info?.signingInfo?.apkContentsSigners?.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }?.toSet() ?: emptySet()

    /** null if the APK can be installed over this app, else the reason it cannot. */
    fun verify(apk: File, expectedCode: Int? = null): String? {
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return "Downloaded file is not a valid APK"
        if (archive.packageName != context.packageName) return "APK is for ${archive.packageName}, not ${context.packageName}"
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (certs(archive) != certs(installed)) return "The new build is signed with a different key than the installed app, so Android will refuse it. " +
            "This happens until the release key is set up in GitHub (see docs/BUILDING.md); one uninstall + install is then needed " +
            "(export or archive your photos first: uninstalling deletes app-private photos)."
        if (archive.longVersionCode <= installed.longVersionCode) return "The download is not newer than the installed version"
        if (expectedCode != null && archive.longVersionCode != expectedCode.toLong()) return "Downloaded build ${archive.longVersionCode} does not match the announced build $expectedCode; try again"
        return null
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings() {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Streams the APK into a PackageInstaller session; Android then asks the user to confirm. */
    fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        // a session left over from an earlier attempt that never finished can leave the installer waiting; drop those first
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        InstallStatus.reset()
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(context.packageName) }
        val id = installer.createSession(params)
        InstallStatus.sessionId = id
        installer.openSession(id).use { s ->
            s.openWrite("update.apk", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o) }; s.fsync(o) }
            val pi = PendingIntent.getBroadcast(context, id, Intent(context, InstallResultReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(pi.intentSender)
        }
    }
}

/** What the system installer last told us, so Settings can show it instead of a silent "handing over". */
object InstallStatus {
    @Volatile var message: String? = null
    @Volatile var answered = false
    /** The install session this attempt created; answers about any other (abandoned, older) session are ignored. -1 = none yet. */
    @Volatile var sessionId = -1
    fun reset() { message = null; answered = false; sessionId = -1 }
}

/** Receives the installer's status; forwards the system confirmation screen to the user. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Abandoning a leftover session makes Android report "aborted" for THAT session; it must not be taken for the result of the new install
        val sid = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (sid != -1 && InstallStatus.sessionId != -1 && sid != InstallStatus.sessionId) {
            DiagnosticLog.add("Ignored installer status for an older session ($sid)")
            return
        }
        InstallStatus.answered = true
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                try {
                    if (confirm == null) throw IllegalStateException("no confirmation screen supplied")
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    InstallStatus.message = "Android's install prompt is open: tap Update"
                } catch (e: Exception) {
                    DiagnosticLog.add("Install prompt could not be opened: ${e.javaClass.simpleName}: ${e.message}")
                    InstallStatus.message = "Android blocked the install prompt (${e.message}). Keep this app on screen and press Download & install again."
                    Toast.makeText(context, InstallStatus.message, Toast.LENGTH_LONG).show()
                }
            }
            PackageInstaller.STATUS_SUCCESS -> { DiagnosticLog.add("Update installed"); InstallStatus.message = "Update installed" }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                DiagnosticLog.add("Update install cancelled or aborted")
                InstallStatus.message = "The install was cancelled or aborted. Press Download & install again and tap Update on Android's prompt."
                Toast.makeText(context, InstallStatus.message, Toast.LENGTH_LONG).show()
            }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                DiagnosticLog.add("Update install failed: $msg")
                InstallStatus.message = "Update failed: $msg"
                Toast.makeText(context, "Update failed: $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
