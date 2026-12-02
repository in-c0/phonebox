package ambient.voice.android

import ambient.voice.Profile
import ambient.voice.Profiles
import ambient.voice.WakeVerifier
import ambient.voice.WakeWindow
import ambient.voice.Word
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import androidx.annotation.RequiresApi
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/** Downloads the Korean Vosk model once (≈87 MB) into private storage. Audio never leaves the phone. */
object VoskModels {
    private const val NAME = "vosk-model-small-ko-0.22"
    private const val URL_ZIP = "https://alphacephei.com/vosk/models/$NAME.zip"

    fun dir(ctx: Context) = File(ctx.noBackupFilesDir, "vosk/$NAME")
    fun ready(ctx: Context) = File(dir(ctx), "am/final.mdl").exists()

    /** Blocking; call off the main thread. [progress] gets 0..100. */
    fun ensure(ctx: Context, progress: (Int) -> Unit): File {
        val target = dir(ctx)
        if (ready(ctx)) return target
        val root = target.parentFile!!; root.mkdirs()
        val tmp = File(root, "dl.zip")
        val c = URL(URL_ZIP).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        val total = c.contentLength.toLong().coerceAtLeast(1)
        c.inputStream.use { input -> tmp.outputStream().use { out ->
            val buf = ByteArray(64 * 1024); var n: Int; var done = 0L; var last = -1
            while (input.read(buf).also { n = it } > 0) {
                out.write(buf, 0, n); done += n
                val pct = (done * 100 / total).toInt(); if (pct != last) { last = pct; progress(pct) }
            }
        } }
        val staging = File(root, "staging"); staging.deleteRecursively()
        ZipInputStream(tmp.inputStream().buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val f = File(staging, e.name)
                if (!f.canonicalPath.startsWith(staging.canonicalPath)) continue // zip-slip guard
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
            }
        }
        tmp.delete(); target.deleteRecursively()
        File(staging, NAME).renameTo(target); staging.deleteRecursively()
        check(ready(ctx)) { "model unpack failed" }
        return target
    }
}

/**
 * Always-on listening: one local Vosk recogniser over the microphone. A wake name in a *partial*
 * result starts a provisional wake at once (sound plays); the words from ~3 s before to ~3 s after
 * are then judged by [WakeVerifier]. Nothing here records to disk or sends audio anywhere.
 */
@RequiresApi(26)
class Ears(
    modelDir: File,
    private val profiles: () -> List<Profile>,
    private val selfSpeaking: () -> Boolean,
    private val onProvisional: (Profile) -> Unit,
    private val onWindow: (Profile, WakeWindow) -> Unit,
    /** Debug: what the local recogniser heard, shown in the on-screen log so false rejects can be read. */
    private val heard: (String) -> Unit = {},
) {
    private val model = Model(modelDir.absolutePath)
    @Volatile private var running = false
    private var thread: Thread? = null

    init { LibVosk.setLogLevel(LogLevel.WARNINGS) }

    @SuppressLint("MissingPermission") // the service only starts after RECORD_AUDIO is granted
    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "ambient-ears").apply { start() }
    }

    fun stop() { running = false; thread?.join(1500); thread = null }

    fun close() { stop(); model.close() }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val source = if (Build.VERSION.SDK_INT >= 29) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.MIC
        val rec = AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate))
        val aec = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } else null
        val ns = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } else null
        val vosk = Recognizer(model, rate.toFloat()).apply { setWords(true) }
        val buf = ShortArray(1600) // 100 ms
        val recent = ArrayDeque<Word>()
        var audioSec = 0.0
        var pending: Pending? = null
        var speakingSeen = false
        try {
            rec.startRecording()
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                audioSec += n / rate.toDouble()
                if (selfSpeaking()) speakingSeen = true
                val final = vosk.acceptWaveForm(buf, n)
                if (final) addWords(recent, vosk.result, audioSec)
                else if (pending == null) {
                    val partial = JSONObject(vosk.partialResult).optString("partial")
                    val p = if (partial.isNotEmpty() && !selfSpeaking()) WakeVerifier.partialHit(partial, profiles()) else null
                    if (p != null) { pending = Pending(p, audioSec, speakingSeen); onProvisional(p) }
                }
                val pd = pending
                if (pd != null && audioSec >= pd.at + WakeVerifier.WINDOW_SEC) {
                    if (!final) addWords(recent, vosk.finalResult, audioSec) // flush what was said after the name
                    val words = recent.filter { it.end >= pd.at - 2 * WakeVerifier.WINDOW_SEC }
                    val hit = words.lastOrNull { w -> pd.profile.wakeWords.any { Profiles.byWord(listOf(pd.profile), w.text) != null || w.text.contains(it) } }
                    val window = WakeWindow(pd.profile.id, hit?.start ?: (pd.at - 1), hit?.end ?: pd.at, words,
                        selfSpeaking = pd.speaking || selfSpeaking())
                    pending = null; speakingSeen = false
                    recent.clear() // the window is judged once; rejected audio leaves no trace
                    onWindow(pd.profile, window)
                }
                while (recent.isNotEmpty() && recent.first().end < audioSec - 10) recent.removeFirst()
                if (pending == null && !selfSpeaking()) speakingSeen = false
            }
        } finally {
            runCatching { rec.stop() }; rec.release(); aec?.release(); ns?.release(); vosk.close()
        }
    }

    private data class Pending(val profile: Profile, val at: Double, val speaking: Boolean)

    private fun addWords(into: ArrayDeque<Word>, json: String, nowSec: Double) {
        val arr = JSONObject(json).optJSONArray("result") ?: return
        val got = (0 until arr.length()).map { i -> arr.getJSONObject(i).let { o -> Word(o.getString("word"), o.getDouble("start"), o.getDouble("end"), o.optDouble("conf", 1.0)) } }
        align(got, nowSec).forEach { into.addLast(it) }
        heard(got.joinToString(" ") { it.text })
    }

    /** Vosk word times may restart after a flush; re-anchor each result so its last word ends at [nowSec]. */
    private fun align(words: List<Word>, nowSec: Double): List<Word> {
        val last = words.maxOfOrNull { it.end } ?: return words
        val shift = nowSec - last
        return if (shift > 1.5 || shift < -0.5) words.map { it.copy(start = it.start + shift, end = it.end + shift) } else words
    }
}
