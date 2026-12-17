package carry

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Model files: downloaded once, resumable, checked by sha256. This is the only code in Carry that opens a connection. */
enum class Model(val file: String, val url: String, val sha: String, val bytes: Long) {
    // Q4_0: llama.cpp repacks it for i8mm/SVE2, its fastest path on this CPU
    BRAIN("sico-gui-4b-q4_0.gguf", "https://huggingface.co/bartowski/Sico-GUI-4B-GGUF/resolve/main/Sico-GUI-4B-Q4_0.gguf", "5038943f1ac81f928b3a99428bff791c9549200ff920a20d4bd98b93cb67cdc4", 2_634_000_000),
    EYES("sico-gui-4b-mmproj-f16.gguf", "https://huggingface.co/bartowski/Sico-GUI-4B-GGUF/resolve/main/mmproj-Sico-GUI-4B-f16.gguf", "94a13556cfb9079d96a6e04787e587a18829cbb6b04f42e4831999e72b9777e3", 672_000_000),
    EARS("ggml-base-q5_1.bin", "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin", "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898", 59_700_000);

    fun at(c: Context) = File(c.noBackupFilesDir, "models/$file")
    private fun stamp(c: Context) = File(at(c).path + ".ok")
    fun ready(c: Context) = at(c).let { f -> f.exists() && runCatching { stamp(c).readText() }.getOrNull() == "${f.length()}:${f.lastModified()}" }

    fun fetch(c: Context, stopped: () -> Boolean, progress: (Long) -> Unit) {
        val dest = at(c); if (ready(c)) return
        dest.parentFile!!.mkdirs()
        if (!dest.exists() || sha(dest) != sha) {
            dest.delete()
            val part = File(dest.path + ".part")
            check(dest.parentFile!!.usableSpace > bytes - part.length() + 500_000_000) { "not enough free storage" }
            var u = URL(url); var conn: HttpURLConnection
            while (true) {
                conn = u.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false; conn.connectTimeout = 15_000; conn.readTimeout = 60_000
                if (part.length() > 0) conn.setRequestProperty("Range", "bytes=${part.length()}-")
                val code = conn.responseCode
                if (code in 300..399) { u = URL(u, conn.getHeaderField("Location")); check(u.protocol == "https"); continue }
                if (code == 416) { conn.disconnect(); break }       // everything is already here; the checksum decides
                if (code == 200) part.delete() else check(code == 206) { "download answered $code" }
                break
            }
            if (conn.responseCode != 416) conn.inputStream.use { i -> java.io.FileOutputStream(part, true).use { o ->
                val b = ByteArray(1 shl 18); var done = part.length(); var n: Int
                while (i.read(b).also { n = it } > 0) { check(!stopped()) { "stopped" }; o.write(b, 0, n); done += n; progress(done) }
            } }
            if (sha(part) != sha) { part.delete(); error("$file arrived damaged; try again") }
            check(part.renameTo(dest))
        }
        stamp(c).writeText("${dest.length()}:${dest.lastModified()}")
    }
    private fun sha(f: File): String {
        val d = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 20); var n: Int; while (i.read(b).also { n = it } > 0) d.update(b, 0, n) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }
}

/** One download at a time, for the whole app, so it survives leaving the screen. */
object Fetch {
    @Volatile var running = false; private set
    @Volatile var line = ""; private set
    @Synchronized fun start(c: Context) {
        if (running) return
        running = true; line = "Starting"; val app = c.applicationContext
        kotlin.concurrent.thread {
            line = runCatching { for (m in listOf(Model.EARS, Model.EYES, Model.BRAIN)) m.fetch(app, { false }) { line = "${m.file}: ${it / 1_000_000} of ${m.bytes / 1_000_000} MB" } }.fold({ "" }, { "Download stopped: ${it.message}" })
            running = false; CarryService.replan()
        }
    }
}
