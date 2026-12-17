package carry

import com.inc0.carry.R
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** One published build: a GitHub release tagged carry-v<versionCode> holding one APK and carry.json, which states its sha256. */
data class Release(val code: Long, val name: String, val url: String, val sha: String)

/**
 * Carry updates itself. Models and settings are in the app's own files, which an update keeps; the app restarts, so the
 * model is read into memory again. Android accepts an update only when it is signed with the same key as this one.
 */
object Update {
    // Not api.github.com: that allows 60 requests an hour for a whole home network and then answers 403.
    private const val LIST = "https://github.com/in-c0/phonebox/releases.atom"
    private const val FILES = "https://github.com/in-c0/phonebox/releases/download"
    private const val EVERY_MS = 60 * 60_000L
    @Volatile var line = ""; private set
    @Volatile private var running = false
    @Volatile private var checkedAt = -EVERY_MS
    private var offered = 0L                             // one automatic install per build and process: a refused one must not ask again and again
    @Volatile var screen: Activity? = null               // the Carry screen in front, if any

    /** The highest build number named in the list of releases, if it is above [have]. */
    fun newest(atom: String, have: Long): Long? = Regex("<id>tag:github\\.com,2008:Repository/\\d+/carry-v(\\d+)</id>").findAll(atom).mapNotNull { it.groupValues[1].toLongOrNull() }.filter { it > have }.maxOrNull()
    /** What release.sh wrote about build [code]. */
    fun about(json: String, code: Long): Release { val o = JSONObject(json); val sha = o.getString("sha256"); val file = o.getString("file")
        require(o.getLong("code") == code && Regex("[0-9a-f]{64}").matches(sha) && Regex("[A-Za-z0-9.-]+\\.apk").matches(file)) { "the release is not described correctly" }
        return Release(code, o.getString("name"), "$FILES/carry-v$code/$file", sha) }

    fun on(c: Context) = c.getSharedPreferences("carry", Context.MODE_PRIVATE).getBoolean("updates", true)
    fun allowed(c: Context) = c.packageManager.canRequestPackageInstalls()

    /** By itself: at most hourly, on unmetered networks, and it installs only while nobody is using Carry. [now]: the owner pressed the button. */
    fun check(context: Context, now: Boolean = false) {
        val c = context.applicationContext
        if (running || (!now && (!on(c) || !allowed(c) || SystemClock.elapsedRealtime() - checkedAt < EVERY_MS || c.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered))) return
        running = true; line = "Looking for an update"
        kotlin.concurrent.thread(name = "carry-update") {
            line = try {
                val info = c.packageManager.getPackageInfo(c.packageName, 0)
                val b = newest(read(LIST), info.longVersionCode)?.let { about(read("$FILES/carry-v$it/carry.json"), it) }
                val dir = File(c.cacheDir, "updates").apply { mkdirs() }
                if (b == null) { dir.listFiles()?.forEach { it.delete() }; checkedAt = SystemClock.elapsedRealtime(); "Carry ${info.versionName} is the newest" }
                else {
                    val apk = File(dir, "${b.code}.apk")
                    if (!apk.exists() || sha(apk) != b.sha) { dir.listFiles()?.forEach { it.delete() }; line = "Downloading ${b.name}"; open(b.url).inputStream.use { i -> apk.outputStream().use { i.copyTo(it) } } }
                    if (sha(apk) != b.sha) { apk.delete(); error("the download arrived damaged") }
                    if (!now && (screen != null || CarryService.busy || Fetch.running || CarryService.loadingModel)) "${b.name} is ready and installs when Carry is not in use"
                    else { checkedAt = SystemClock.elapsedRealtime(); if (!now && offered == b.code) "${b.name} is ready. Press Update now" else { offered = b.code; Diary.add("UPDATE installing ${b.name}"); install(c, apk); "Installing ${b.name}" } }
                }
            } catch (t: Throwable) { Diary.add("UPDATE failed: $t"); if (!now) checkedAt = SystemClock.elapsedRealtime(); "Update failed: ${t.message}" } finally { running = false }
        }
    }
    private fun read(from: String) = open(from).inputStream.bufferedReader().use { it.readText() }
    private fun open(from: String): HttpURLConnection { var u = URL(from)
        repeat(6) { val h = u.openConnection() as HttpURLConnection; h.instanceFollowRedirects = false; h.connectTimeout = 15_000; h.readTimeout = 60_000
            when (val code = h.responseCode) { in 300..399 -> { u = URL(u, h.getHeaderField("Location")); check(u.protocol == "https") }; 200 -> return h; else -> error("GitHub answered $code") } }
        error("too many redirects") }
    private fun sha(f: File): String { val d = MessageDigest.getInstance("SHA-256"); f.inputStream().use { i -> val b = ByteArray(1 shl 16); var n: Int; while (i.read(b).also { n = it } > 0) d.update(b, 0, n) }; return d.digest().joinToString("") { "%02x".format(it) } }
    private fun install(c: Context, apk: File) {
        val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(c.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 34) setRequestUpdateOwnership(true) }
        val pi = c.packageManager.packageInstaller; val id = pi.createSession(p)
        pi.openSession(id).use { s -> apk.inputStream().use { i -> s.openWrite("carry", 0, apk.length()).use { o -> i.copyTo(o); s.fsync(o) } }
            s.commit(PendingIntent.getBroadcast(c, 7, Intent(c, Updated::class.java), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0).intentSender) }
    }
    fun result(s: String) { line = s; Diary.add("UPDATE $s") }
}

/** Android's answer to an install, and the restart after one. */
class Updated : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Diary.open(c)
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) { Update.result("installed"); runCatching { CarryService.start(c) }.onFailure { Diary.add("RESTART refused: $it") }; return }
        when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> Update.result("installed")
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {       // Android asks until Carry itself has installed one update
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                Update.result("Android asks you to confirm the update")
                val front = Update.screen
                if (front != null) front.startActivity(ask)
                else c.getSystemService(NotificationManager::class.java).notify(2, Notification.Builder(c, "carry").setSmallIcon(R.drawable.ic_carry).setContentTitle("Carry update").setContentText("Tap to install").setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(c, 8, ask, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
            }
            else -> Update.result("not installed: ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: s}")
        }
    }
}
