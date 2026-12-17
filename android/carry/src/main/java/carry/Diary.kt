package carry

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What Carry did lately, for finding out why something did not work. Stays in the app's private files until the owner shares it. */
object Diary {
    private var file: File? = null
    @Synchronized fun open(c: Context) { if (file == null) file = File(c.noBackupFilesDir, "diary.txt") }
    @Synchronized fun add(line: String) { val f = file ?: return
        runCatching { if (f.length() > 60_000) f.writeText(f.readText().takeLast(30_000)); f.appendText(SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT).format(Date()) + "  " + line.replace('\n', ' ') + "\n") } }
    /** Why Android ended the app the last times. */
    fun exits(c: Context, n: Int = 4) = c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, n)
    fun why(e: ApplicationExitInfo) = when (e.reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "the phone ran out of memory"; ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash in the model code"; ApplicationExitInfo.REASON_CRASH -> "crash in the app"
        ApplicationExitInfo.REASON_ANR -> "the app stopped answering"; ApplicationExitInfo.REASON_SIGNALED -> "killed by signal ${e.status}"; ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Android said it used too much"
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "closed by you or an update"; else -> "reason ${e.reason}" }
    fun report(c: Context): String { open(c)
        val m = ActivityManager.MemoryInfo().also { c.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val exits = exits(c).joinToString("\n") { "${SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(Date(it.timestamp))}  ${why(it)}; ${it.description ?: ""}; used ${it.pss / 1024} MB" }
        return "Carry ${c.packageManager.getPackageInfo(c.packageName, 0).versionName}, ${Build.MODEL}, Android ${Build.VERSION.RELEASE}\nMemory ${m.availMem shr 20} of ${m.totalMem shr 20} MB free, low: ${m.lowMemory}\nNow: ${CarryService.asleep(c) ?: "ready"}; ${CarryService.status}\n\nEnded before:\n$exits\n\n" +
            synchronized(this) { runCatching { file!!.readText().takeLast(12_000) }.getOrDefault("") } }
}
