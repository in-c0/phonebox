package ambient.voice.android

import ambient.voice.Confirmer
import ambient.voice.TextVerifier
import ambient.voice.WhisperRun
import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Second-stage wake confirmer on the phone: whisper.cpp (same commit and model as android/ambient-bench) over the
 * ~4 s around a spotted name. Runs only on provisional wakes. Model: ggml-base-q5_1 (≈60 MB), downloaded once and
 * checked by sha256. If it can't load, the spotter alone decides (stage-1 behaviour).
 */
class Whisper private constructor(private val ctx: Long, private val vad: Long) : Confirmer {
    /** Silero's speech probability per frame over [pcm]; null when the VAD model isn't available (then nothing is trimmed). */
    fun vadProbs(pcm: ShortArray): FloatArray? {
        if (vad == 0L || pcm.isEmpty()) return null
        val f = FloatArray(pcm.size) { pcm[it] / 32768f }
        return synchronized(this) { nVadProbs(vad, f) }
    }

    /** Wake confirmation (bench-measured settings). */
    override fun transcribe(pcm: ShortArray): String? = run(pcm, suppressNst = true)

    /** Dictation: non-speech is labelled, not forced into words, so [WhisperRun.clean] can drop it. */
    fun dictate(pcm: ShortArray): String? = run(pcm, suppressNst = false)

    private fun run(pcm: ShortArray, suppressNst: Boolean): String? {
        if (pcm.isEmpty()) return null
        val f = FloatArray(pcm.size) { pcm[it] / 32768f }
        val t0 = System.nanoTime()
        val raw = synchronized(this) { nTranscribe(ctx, f, "ko", if (suppressNst) TextVerifier.PROMPT else WhisperRun.DICTATION_PROMPT, WhisperRun.THREADS, WhisperRun.audioCtx(pcm.size), WhisperRun.maxTokens(pcm.size), suppressNst) }?.trim()
        lastRaw = raw.orEmpty()
        val out = raw?.let { WhisperRun.clean(it) }
        lastMs = (System.nanoTime() - t0) / 1_000_000; lastSec = pcm.size / 16_000.0
        return out
    }

    /** Wall time of the last transcription and the audio length it covered, for diagnostics (speed on the real phone). */
    @Volatile var lastMs = 0L; private set
    @Volatile var lastSec = 0.0; private set
    /** Whisper's text before [WhisperRun.clean], for diagnostics when the two differ. */
    @Volatile var lastRaw = ""; private set

    fun close() = nFree(ctx)

    companion object {
        const val URL_MODEL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin"
        const val SHA256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"
        const val URL_VAD = "https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v6.2.0.bin"
        const val VAD_SHA256 = "2aa269b785eeb53a82983a20501ddf7c1d9c48e33ab63a41391ac6c9f7fb6987"

        init { System.loadLibrary("ambientwhisper") }
        /** CPU features of the ggml variant picked for this phone, after [load]. */
        var cpu: String = ""; private set
        @JvmStatic private external fun nBackends(dir: String): String
        @JvmStatic private external fun nVadInit(path: String): Long
        @JvmStatic private external fun nVadProbs(vctx: Long, pcm: FloatArray): FloatArray?
        @JvmStatic private external fun nInit(path: String): Long
        @JvmStatic private external fun nFree(ctx: Long)
        @JvmStatic private external fun nTranscribe(ctx: Long, pcm: FloatArray, lang: String, prompt: String, threads: Int, audioCtx: Int, maxTokens: Int, suppressNst: Boolean): String?

        fun file(c: Context) = File(c.noBackupFilesDir, "whisper/ggml-base-q5_1.bin")

        /** Blocking. Downloads (once) and loads the model; null if anything fails. */
        fun load(c: Context, progress: (Int) -> Unit): Whisper? = runCatching {
            val f = file(c)
            // Hashing 60 MB took most of the start-up on the phone; hash once, then trust a size+mtime stamp.
            val stamp = File(f.parentFile, "verified")
            val mark = "${f.length()}:${f.lastModified()}"
            val verified = f.exists() && runCatching { stamp.readText() }.getOrNull() == mark
            if (!verified && (!f.exists() || sha(f) != SHA256)) fetch(URL_MODEL, SHA256, f, progress)
            if (!verified) runCatching { stamp.writeText("${f.length()}:${f.lastModified()}") }
            cpu = nBackends(c.applicationInfo.nativeLibraryDir)
            val h = nInit(f.absolutePath)
            // VAD (0.9 MB): optional; without it dictation just isn't trimmed to speech.
            val vf = File(f.parentFile, "ggml-silero-v6.2.0.bin")
            val vad = runCatching {
                if (!vf.exists() || sha(vf) != VAD_SHA256) fetch(URL_VAD, VAD_SHA256, vf) {}
                nVadInit(vf.absolutePath)
            }.getOrDefault(0L)
            if (h == 0L) null else Whisper(h, vad)
        }.getOrNull()

        private fun fetch(url: String, sha256: String, dest: File, progress: (Int) -> Unit) {
            dest.parentFile!!.mkdirs()
            val tmp = File(dest.parentFile, dest.name + ".tmp")
            var u = URL(url)
            var conn: HttpURLConnection
            while (true) { // HF answers with a redirect to its CDN
                conn = u.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false; conn.connectTimeout = 15_000; conn.readTimeout = 60_000
                if (conn.responseCode in 300..399) { u = URL(u, conn.getHeaderField("Location")); continue }
                break
            }
            val total = conn.contentLength.toLong().coerceAtLeast(1)
            conn.inputStream.use { i -> tmp.outputStream().use { o ->
                val b = ByteArray(65536); var n: Int; var done = 0L; var last = -1
                while (i.read(b).also { n = it } > 0) { o.write(b, 0, n); done += n; val p = (done * 100 / total).toInt(); if (p != last) { last = p; progress(p) } }
            } }
            check(sha(tmp) == sha256) { "hash mismatch for ${dest.name}" }
            check(tmp.renameTo(dest))
        }

        private fun sha(f: File): String {
            val d = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { i -> val b = ByteArray(65536); var n: Int; while (i.read(b).also { n = it } > 0) d.update(b, 0, n) }
            return d.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
