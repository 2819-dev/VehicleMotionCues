package com.vmc.motioncues

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/** A published version of the app (a GitHub Release with an APK attached). */
data class Release(val versionName: String, val apkUrl: String, val notes: String)

/**
 * Checks GitHub Releases for a newer version, downloads it, makes sure it really is this app
 * signed with the same key, and installs it.
 *
 * On Android 12+ an app that installed its current version can update itself without asking.
 * Otherwise Android shows one "Install" confirmation, which we raise directly when the app is
 * open, or as a notification when it isn't.
 */
object Updater {
    private const val TAG = "MotionCuesUpdater"

    sealed class State {
        object Idle : State()
        object Checking : State()
        data class UpToDate(val version: String) : State()
        data class Available(val release: Release) : State()
        data class Downloading(val release: Release, val percent: Int) : State()
        object Installing : State()
        object WaitingForConfirmation : State()
        data class Error(val message: String) : State()
    }

    @Volatile var state: State = State.Idle
        private set
    private val listeners = mutableSetOf<(State) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    fun addListener(l: (State) -> Unit) = synchronized(listeners) { listeners += l }
    fun removeListener(l: (State) -> Unit) = synchronized(listeners) { listeners -= l }

    internal fun setState(s: State) {
        state = s
        val copy = synchronized(listeners) { listeners.toList() }
        main.post { copy.forEach { it(s) } }
    }

    // ---------- Pure helpers (unit-tested) ----------

    /** Parses GitHub's "latest release" JSON. Returns null if it has no APK attached. */
    fun parseRelease(json: String): Release? {
        val o = JSONObject(json)
        val tag = o.optString("tag_name").removePrefix("v").trim()
        if (tag.isEmpty()) return null
        val assets = o.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) {
                return Release(tag, a.getString("browser_download_url"), o.optString("body"))
            }
        }
        return null
    }

    /** True if dotted version [remote] (e.g. "1.10") is newer than [local] (e.g. "1.9"). */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.split('.', '-', '+').map { it.toIntOrNull() ?: 0 }
        val r = parts(remote); val l = parts(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }; val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    // ---------- Network ----------

    /** Blocking: fetches the latest release. Call off the main thread. */
    fun fetchLatest(url: String = BuildConfig.UPDATE_URL): Release? {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 30_000; readTimeout = 30_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MotionCues-Android")
        }
        try {
            if (c.responseCode == 404) return null          // no releases published yet
            if (c.responseCode !in 200..299) throw java.io.IOException("Server said ${c.responseCode}")
            return parseRelease(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }

    /** Blocking: downloads the APK into the app's cache. */
    fun download(ctx: Context, release: Release, progress: (Int) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "MotionCues-${release.versionName}.apk")
        var url = URL(release.apkUrl)
        var c: HttpURLConnection
        var hops = 0
        while (true) {   // GitHub redirects downloads to its file CDN
            c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000; readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MotionCues-Android")
            }
            if (c.responseCode in 301..308 && hops++ < 5) {
                url = URL(url, c.getHeaderField("Location")); c.disconnect(); continue
            }
            break
        }
        try {
            if (c.responseCode !in 200..299) throw java.io.IOException("Download failed (${c.responseCode})")
            val total = c.contentLengthLong
            c.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L; var lastPct = -1
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        output.write(buf, 0, n); done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != lastPct) { lastPct = pct; progress(pct) }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        return out
    }

    // ---------- Safety check ----------

    /** Returns null if [apk] is a newer build of this app signed with the same key, else why not. */
    fun verify(ctx: Context, apk: File): String? {
        val pm = ctx.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(apk.path, flags) ?: return "Downloaded file isn't an app"
        if (archive.packageName != ctx.packageName) return "Downloaded app is a different app"
        val installed = pm.getPackageInfo(ctx.packageName, flags)
        if (archive.longVersionCode <= installed.longVersionCode) return "Downloaded version isn't newer"
        val a = certDigests(archive); val b = certDigests(installed)
        if (a.isEmpty() || a != b) return "Downloaded app isn't signed by the same developer"
        return null
    }

    private fun certDigests(p: PackageInfo): Set<String> {
        val si = p.signingInfo ?: return emptySet()
        val sigs = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        return sigs.orEmpty().map { s ->
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    // ---------- Install ----------

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    /** Hands the APK to Android's package installer. The result arrives at [UpdateInstallReceiver]. */
    fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val pi = PendingIntent.getBroadcast(
                ctx, id, Intent(ctx, UpdateInstallReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pi.intentSender)
        }
        setState(State.Installing)
    }

    // ---------- Flows ----------

    /** "Check for updates" button. */
    fun checkNow(ctx: Context) {
        if (state is State.Checking || state is State.Downloading || state is State.Installing) return
        setState(State.Checking)
        val app = ctx.applicationContext
        worker.execute {
            try {
                val r = fetchLatest()
                setState(if (r != null && isNewer(r.versionName, currentVersion(app))) State.Available(r) else State.UpToDate(currentVersion(app)))
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed", e)
                setState(State.Error("Couldn't check for updates. Are you online?"))
            }
        }
    }

    /** "Install update" button. */
    fun downloadAndInstall(ctx: Context, release: Release) {
        if (state is State.Downloading || state is State.Installing) return
        val app = ctx.applicationContext
        setState(State.Downloading(release, 0))
        worker.execute {
            try {
                val apk = download(app, release) { pct -> setState(State.Downloading(release, pct)) }
                verify(app, apk)?.let { setState(State.Error(it)); apk.delete(); return@execute }
                install(app, apk)
            } catch (e: Exception) {
                Log.w(TAG, "Update download/install failed", e)
                setState(State.Error("Update failed: ${e.message ?: "unknown error"}"))
            }
        }
    }

    /**
     * Background auto-update (from [UpdateWorker]). Blocking. Never installs while the dots are
     * on, because installing restarts the app; it tries again when they're turned off.
     */
    fun autoUpdate(ctx: Context) {
        if (!Prefs(ctx).autoUpdate) return
        val r = fetchLatest() ?: return
        if (!isNewer(r.versionName, currentVersion(ctx))) return
        setState(State.Available(r))
        if (MotionCueService.running) return
        if (!canInstall(ctx)) {
            notify(ctx, ctx.getString(R.string.update_available_title, r.versionName),
                ctx.getString(R.string.update_tap_to_allow), openAppIntent(ctx))
            return
        }
        val apk = download(ctx, r) { pct -> setState(State.Downloading(r, pct)) }
        verify(ctx, apk)?.let { setState(State.Error(it)); apk.delete(); return }
        install(ctx, apk)
    }

    fun currentVersion(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: BuildConfig.VERSION_NAME

    // ---------- Notifications ----------

    private const val CHANNEL = "updates"
    internal const val NOTIF_ID = 2

    fun openAppIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 10, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun notify(ctx: Context, title: String, text: String, tap: PendingIntent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, ctx.getString(R.string.update_channel), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        nm.notify(NOTIF_ID, NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build())
    }
}
