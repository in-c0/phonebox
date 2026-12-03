package ambient.voice.android

import net.oxog.phonebox.ambient.R
import ambient.voice.Profiles
import ambient.voice.Text
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.annotation.RequiresApi
import net.oxog.phonebox.ambient.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Diagnostics that reach the developers without Ji sending screenshots: events, reasons, numbers.
 * Words other than wake names are masked on the phone; audio and dictated text never leave it.
 * Endpoint: Ji Line /ambient/report (write-only, rate-limited).
 */
object Diag {
    private const val URL_REPORT = "https://ji-line.wldud5192.workers.dev/ambient/report"
    private const val URL_AUDIO = "https://ji-line.wldud5192.workers.dev/ambient/audio"
    private val buf = ArrayList<String>()
    @Volatile private var lastFlush = 0L

    /** Keep wake names, replace every other Korean word with "·". Log text is English; speech is Korean. */
    fun mask(text: String): String {
        val names = Profiles.grammar(Profiles.DEFAULTS).map(Text::norm)
        return Regex("\\p{IsHangul}+").replace(text) { m ->
            val w = m.value.lowercase()
            if (names.any { n -> w.startsWith(n) || n.contains(w) }) m.value else "·"
        }
    }

    @Synchronized fun event(line: String) {
        buf += "${System.currentTimeMillis() / 1000 % 100000}s $line"
        if (buf.size > 60) buf.removeAt(0)
    }

    /** Off the main thread. Sends what accumulated since the last flush. */
    fun flush(kind: String = "log", force: Boolean = false) {
        val events: List<String>
        synchronized(this) {
            if (buf.isEmpty() || (!force && System.currentTimeMillis() - lastFlush < 60_000)) return
            events = buf.toList(); buf.clear(); lastFlush = System.currentTimeMillis()
        }
        post(kind, events)
    }

    fun post(kind: String, events: List<String>) {
        runCatching {
            val c = URL(URL_REPORT).openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 5_000; c.readTimeout = 8_000
            c.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject().put("kind", kind).put("version", "${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE})")
                .put("device", Build.MODEL).put("os", "Android ${Build.VERSION.RELEASE} (${Build.VERSION.SDK_INT})").put("events", JSONArray(events))
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            c.responseCode
        }
    }

    /**
     * Test recording upload (only when the owner switched it on): raw 16 kHz mono samples, little-endian, to a
     * write-only route. Off the main thread. Returns whether the server took it.
     */
    fun postAudio(reason: String, startedAtMs: Long, pcm: ShortArray): Boolean = runCatching {
        val q = "kind=${java.net.URLEncoder.encode(reason, "UTF-8")}&v=${BuildConfig.VERSION_NAME}&t=$startedAtMs&sec=${pcm.size / 16_000}"
        val c = URL("$URL_AUDIO?$q").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 8_000; c.readTimeout = 60_000
        c.setRequestProperty("Content-Type", "application/octet-stream"); c.setFixedLengthStreamingMode(pcm.size * 2)
        val bytes = java.nio.ByteBuffer.allocate(pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(pcm) }.array()
        c.outputStream.use { it.write(bytes) }
        c.responseCode == 200
    }.getOrDefault(false)

    /** Crashes are reported before the normal crash handling runs. */
    fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            val trace = e.stackTraceToString().lines().take(25)
            val th = Thread { post("crash", listOf("thread ${t.name}: $e") + trace) }
            th.start(); runCatching { th.join(3_000) }
            prev?.uncaughtException(t, e)
        }
    }
}

/**
 * Self-update from Ji Line (`/ambient/latest` → {code, name, sha256, bytes}; `/ambient/apk`), written by
 * android/ambient/release.sh. Downloads in the background, verifies the sha256 and installs without a
 * prompt (Android 12+ lets an app update itself). The one thing Android asks once is the "allow
 * installing from this app" switch; until it is on, the app shows a single card for it.
 */
object Updater {
    private const val BASE = "https://ji-line.wldud5192.workers.dev/ambient"
    const val ACTION_STATUS = "net.oxog.phonebox.ambient.UPDATE_STATUS"

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT >= 26 && ctx.packageManager.canRequestPackageInstalls()

    /** Version code an install session was last started for, and when. One session per version at a time. */
    private var tried = 0
    private var triedAt = 0L
    private const val RETRY_MS = 30 * 60_000L

    /**
     * Blocking. Returns a human line for the log, or null when nothing changed.
     * Synchronized, and one install session per version per 30 min: the screen checks on every resume and the install
     * dialog itself pauses and resumes the screen, so 0.2.8 → 0.2.9 started five sessions in eight seconds on Ji's
     * phone and Android aborted four of them.
     */
    @RequiresApi(26)
    @Synchronized
    fun check(ctx: Context): String? {
        val c = URL("$BASE/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 20_000
        val m = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val code = m.optInt("code", 0)
        val sha = m.optString("sha256").lowercase()
        if (code <= BuildConfig.VERSION_CODE || sha.length != 64) return null
        if (!canInstall(ctx)) return "업데이트($code) 있음 — 자동 설치 허용이 꺼져 있어요"
        if (tried == code && System.currentTimeMillis() - triedAt < RETRY_MS) return null
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val apk = File(dir, "Ambient-$code.apk")
        if (!apk.exists() || sha256(apk) != sha) download("$BASE/apk", apk)
        if (sha256(apk) != sha) { apk.delete(); return "업데이트($code) 해시 불일치 — 설치 안 함" }
        tried = code; triedAt = System.currentTimeMillis()
        install(ctx, apk)
        return "업데이트($code) 설치 시작"
    }

    private fun download(url: String, to: File) {
        var u = URL(url)
        repeat(5) {
            val c = u.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 15_000; c.readTimeout = 120_000
            val code = c.responseCode
            if (code in 300..399) { u = URL(u, c.getHeaderField("Location")); return@repeat }
            c.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
            return
        }
    }

    private fun sha256(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(65536); var n: Int; while (i.read(b).also { n = it } > 0) d.update(b, 0, n) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    @RequiresApi(26)
    private fun install(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        if (Build.VERSION.SDK_INT >= 34) params.setRequestUpdateOwnership(true) // Ambient, not the first installer, owns its updates
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            apk.inputStream().use { input -> s.openWrite("ambient", 0, apk.length()).use { out -> input.copyTo(out); s.fsync(out) } }
            val cb = PendingIntent.getBroadcast(ctx, 7, Intent(ctx, UpdateStatus::class.java).setAction(ACTION_STATUS),
                PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            s.commit(cb.intentSender)
        }
    }
}

/** Install result. If Android still wants a tap (older Android, first update), say so with one notification. */
class UpdateStatus : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)
        Diag.event("update status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""}")
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && Build.VERSION.SDK_INT >= 26) {
            @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            // Android asks once (until Ambient is the installer of record). If the screen is open, ask right there.
            if (AmbientActivity.visible) { runCatching { ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onSuccess { return } }
            Notices.show(ctx, 2, "Ambient 업데이트", "탭하면 설치돼요",
                PendingIntent.getActivity(ctx, 8, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        Thread { Diag.flush("update", force = true) }.start()
    }
}

/** After an update or a reboot Android won't let a background start use the microphone; one tap brings it back. */
class Revive : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!ctx.getSharedPreferences("ambient-voice", Context.MODE_PRIVATE).getBoolean("on", false)) return
        if (Build.VERSION.SDK_INT < 26) return
        val replaced = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        Notices.show(ctx, 3, if (replaced) "Ambient 업데이트됨 (${BuildConfig.VERSION_NAME})" else "Ambient 대기 꺼짐",
            "탭하면 다시 들어요",
            PendingIntent.getActivity(ctx, 9, Intent(ctx, AmbientActivity::class.java).putExtra("autostart", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        Thread { Diag.post(if (replaced) "updated" else "boot", listOf(intent.action ?: "")) }.start()
    }
}

object Notices {
    @RequiresApi(26)
    fun show(ctx: Context, id: Int, title: String, text: String, tap: PendingIntent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ambient-notice", "Ambient 알림", NotificationManager.IMPORTANCE_LOW))
        nm.notify(id, Notification.Builder(ctx, "ambient-notice").setSmallIcon(R.drawable.ic_ambient_glyph)
            .setContentTitle(title).setContentText(text).setContentIntent(tap).setAutoCancel(true).build())
    }
}
