package com.fieldsurvey.app.update

import com.fieldsurvey.core.UpdateRule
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
        try { readCheck(c) } finally { c.disconnect() }
    } catch (e: Exception) { UpdateCheck.Failed("Could not check: ${e.javaClass.simpleName}: ${e.message}") }

    private fun readCheck(c: HttpURLConnection): UpdateCheck =
        if (c.responseCode == 404) UpdateCheck.Failed("No ${channel().label} build has been published yet" + if (channel() != UpdateChannel.ALPHA) " (promote one in GitHub → Actions → Promote build)" else "")
        else if (c.responseCode != 200) UpdateCheck.Failed("Server answered HTTP ${c.responseCode}")
        else {
            val j = Json.parseToJsonElement(c.inputStream.bufferedReader().use { it.readText() }) as JsonObject
            val info = UpdateInfo(
                j["versionCode"]?.jsonPrimitive?.intOrNull ?: 0, j["versionName"]?.jsonPrimitive?.contentOrNull ?: "?",
                j["commit"]?.jsonPrimitive?.contentOrNull, j["signing"]?.jsonPrimitive?.contentOrNull, j["apk"]?.jsonPrimitive?.contentOrNull)
            if (info.versionCode > BuildConfig.VERSION_CODE) UpdateCheck.Available(info) else UpdateCheck.UpToDate(info)
        }

    private val apkFile get() = File(File(context.cacheDir, "update"), "update.apk")

    /**
     * The APK already downloaded for this build, if it is complete and still installable, so pressing Download & install again
     * (for example after the install prompt was dismissed) does not fetch the same file twice.
     */
    fun alreadyDownloaded(info: UpdateInfo): File? = apkFile.takeIf { it.isFile && it.length() > 0 && verify(it, info.versionCode) == null }

    /** Downloads the APK; returns the file or throws with a readable message. */
    fun download(info: UpdateInfo, onProgress: (String) -> Unit): File {
        val dir = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val out = apkFile
        val part = File(dir, "update.apk.part")      // renamed only once complete, so a cut-off download is never reused
        // the versioned file named by the manifest, so the APK always matches the version that was checked
        val name = info.apk?.takeIf { Regex("""^[A-Za-z0-9._-]+\.apk$""").matches(it) } ?: "FieldSurveyCamera-latest.apk"
        val c = open("$base/$name")
        try {
        if (c.responseCode != 200) throw java.io.IOException("Download failed: HTTP ${c.responseCode}")
        val total = c.contentLengthLong
        var lastReport = 0L
        c.inputStream.use { input -> part.outputStream().use { o ->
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
        if (total > 0 && part.length() != total) throw java.io.IOException("Download incomplete (${part.length()} of $total bytes); try again")
        if (!part.renameTo(out)) throw java.io.IOException("Could not save the download; try again")
        return out
        } finally { c.disconnect() }      // also on an error, so the connection is not left open
    }

    private fun certs(info: PackageInfo?): Set<String> =
        info?.signingInfo?.apkContentsSigners?.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }?.toSet() ?: emptySet()

    /** null if the APK can be installed over this app, else the reason it cannot. */
    fun verify(apk: File, expectedCode: Int? = null): String? {
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return "Downloaded file is not a valid APK"
        val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return UpdateRule.refusal(archive.packageName, context.packageName, certs(archive), certs(installed),
            archive.longVersionCode, installed.longVersionCode, expectedCode)
    }

    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /** Android's "Install unknown apps" switch for this app; launched from the Settings screen so it can carry on once allowed. */
    fun installPermissionIntent(): Intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    /** Streams the APK into a PackageInstaller session; Android then asks the user to confirm. */
    fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        // a session left over from an earlier attempt that never finished can leave the installer waiting; drop those first
        InstallStatus.reset()      // before abandoning, so the "aborted" Android sends for those old sessions is never taken for this one
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(context.packageName) }
        val id = installer.createSession(params)
        InstallStatus.sessionId = id
        installer.openSession(id).use { s ->
            s.openWrite("update.apk", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o) }; s.fsync(o) }
            val pi = PendingIntent.getBroadcast(context, id, Intent(context, InstallResultReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(pi.intentSender)
        }
        DiagnosticLog.add("Update handed to Android's installer (session $id)")
    }
}

/** What the system installer last told us, so Settings can show it instead of a silent "handing over". */
object InstallStatus {
    @Volatile var message: String? = null
    @Volatile var answered = false
    /** The install session this attempt created; answers about any other (abandoned, older) session are ignored. -1 = none yet. */
    @Volatile var sessionId = UpdateRule.NO_SESSION
    /**
     * Android's install prompt, waiting to be opened. The Settings screen opens it itself: Android can quietly refuse (no error,
     * nothing on screen) to open it from the background receiver, the likely reason a second download used to be needed.
     * Kept until the install finishes so the prompt can be reopened without downloading again. Compose state, so the screen sees it.
     */
    var pendingConfirm by mutableStateOf<Intent?>(null)
    /** True while the Settings screen is waiting to open the prompt itself. */
    @Volatile var screenWaiting = false
    fun reset() { message = null; answered = false; sessionId = UpdateRule.NO_SESSION; pendingConfirm = null }
}

/** Receives the installer's status; forwards the system confirmation screen to the user. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Abandoning a leftover session makes Android report "aborted" for THAT session; it must not be taken for the result of the new install
        val sid = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, UpdateRule.NO_SESSION)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val asks = status == PackageInstaller.STATUS_PENDING_USER_ACTION
        val open = sid != UpdateRule.NO_SESSION && runCatching { context.packageManager.packageInstaller.getSessionInfo(sid) != null }.getOrDefault(false)
        if (!UpdateRule.acceptsInstallerStatus(sid, InstallStatus.sessionId, asks, open)) {
            DiagnosticLog.add("Ignored installer status $status for an older session ($sid)")
            return
        }
        if (!asks) InstallStatus.pendingConfirm = null
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm == null) {
                    DiagnosticLog.add("Installer asked for confirmation but supplied no prompt")
                    InstallStatus.message = "Android did not supply an install prompt. Press Download & install again."
                } else {
                    DiagnosticLog.add("Installer is ready to show its prompt (session $sid)")
                    InstallStatus.pendingConfirm = confirm
                    // The Settings screen opens it when it is waiting; otherwise try from here (works while the app is on screen)
                    if (!InstallStatus.screenWaiting) {
                        try {
                            context.startActivity(Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            InstallStatus.message = "Android's install prompt should be open: tap Update. If it is not, press Open install prompt."
                        } catch (e: Exception) {
                            DiagnosticLog.add("Install prompt could not be opened: ${e.javaClass.simpleName}: ${e.message}")
                            InstallStatus.message = "Android's install prompt is ready: open Settings > Updates and press Open install prompt."
                            Toast.makeText(context, InstallStatus.message, Toast.LENGTH_LONG).show()
                        }
                    }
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
        InstallStatus.answered = true
    }
}
