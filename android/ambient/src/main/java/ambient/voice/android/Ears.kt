package ambient.voice.android

import ambient.voice.CaptureRecovery
import ambient.voice.MicWatch
import ambient.voice.Profile
import ambient.voice.Asr
import ambient.voice.WakeStream
import ambient.voice.WakeWindow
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
    /** WakeGrammar.json(assets/wake-fillers.txt): names + vocabulary fillers (see WakeGrammar). */
    private val grammar: String,
    private val profiles: () -> List<Profile>,
    private val selfSpeaking: () -> Boolean,
    private val onProvisional: (Profile) -> Unit,
    private val onWindow: (Profile, WakeWindow) -> Unit,
    /** Debug: what the local recogniser heard, shown in the on-screen log so false rejects can be read. */
    private val heard: (String) -> Unit = {},
    private val onQuiet: ((WakeWindow) -> Unit)? = null,
    /** Diagnostics about the microphone itself (numbers only). */
    private val note: (String) -> Unit = {},
    /** Why the microphone isn't reaching us right now; null when it is. */
    private val onDeaf: (MicWatch.Reason?) -> Unit = {},
    /** Test recording, when the owner switched it on (see TestTape). */
    private val tape: ambient.voice.TestTape? = null,
) {
    private val model = Model(modelDir.absolutePath)
    @Volatile private var running = false
    /** Non-null while awake with Whisper available: the mic stays here and feeds dictation instead of the spotter. */
    @Volatile var dictation: ambient.voice.Segmenter? = null
    @Volatile private var thread: Thread? = null

    init { LibVosk.setLogLevel(LogLevel.WARNINGS) }

    @SuppressLint("MissingPermission") // the service only starts after RECORD_AUDIO is granted
    fun start() {
        if (running) return
        running = true
        val captureThread = Thread({ loop() }, "ambient-ears")
        thread = captureThread
        captureThread.start()
    }

    fun stop() { running = false; thread?.join(1500); thread = null }

    fun close() { stop(); model.close() }

    private fun isCapturing() = running && thread === Thread.currentThread()

    private fun loop() {
        val recovery = CaptureRecovery()
        try {
            while (isCapturing()) {
                capture(recovery)
                if (!isCapturing()) break
                note("ears: reopening microphone after capture failure")
                // Slow retries keep a busy/unavailable microphone from spinning in a foreground service.
                Thread.sleep(recovery.retryDelayMs())
            }
        } finally {
            // One test tape spans every reopen; it ends when listening stops.
            tape?.close()
        }
    }

    @SuppressLint("MissingPermission")
    private fun capture(recovery: CaptureRecovery) {
        val rate = 16_000
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val source = if (Build.VERSION.SDK_INT >= 29) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.MIC
        val rec = try {
            AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate))
        } catch (e: RuntimeException) {
            note("ears: microphone open failed: ${e.javaClass.simpleName}")
            onDeaf(MicWatch.Reason.READ_FAILED)
            return
        }
        var aec: AcousticEchoCanceler? = null
        var ns: NoiseSuppressor? = null
        var recognizer: Recognizer? = null
        try {
            check(rec.state == AudioRecord.STATE_INITIALIZED)
            aec = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            ns = runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            rec.startRecording()
            check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val vosk = Recognizer(model, rate.toFloat(), grammar).also { recognizer = it; it.setWords(true) }
            val asr = object : Asr {
                override fun accept(buf: ShortArray, n: Int) = vosk.acceptWaveForm(buf, n)
                override fun result(): String = vosk.result
                override fun partial(): String = vosk.partialResult
                override fun flush(): String = vosk.finalResult
            }
            val watch = MicWatch(note, onDeaf)
            val stream = WakeStream(asr, profiles, selfSpeaking, onProvisional, onWindow, { t -> if (t.isNotBlank()) watch.heardResult(); heard(t) }, rate, onQuiet)
            val buf = ShortArray(1600) // 100 ms
            note("ears: init=${rec.state == AudioRecord.STATE_INITIALIZED} recording=${rec.recordingState == AudioRecord.RECORDSTATE_RECORDING} source=$source aec=${aec != null} ns=${ns != null}")
            var silenced: Boolean? = null; var i = 0
            while (isCapturing()) {
                val n = rec.read(buf, 0, buf.size)
                if (!isCapturing()) break
                // once a second: has the system silenced this capture (another app holds the microphone)?
                if (i++ % 10 == 0 && Build.VERSION.SDK_INT >= 29) silenced = runCatching { rec.activeRecordingConfiguration?.isClientSilenced }.getOrNull()
                watch.feed(buf, n, silenced)
                // Don't circumvent Android's audio arbitration. Resume on the same recorder when it unsilences us.
                if (recovery.shouldReopen(n, deadObject = n == AudioRecord.ERROR_DEAD_OBJECT)) {
                    onDeaf(MicWatch.Reason.READ_FAILED)
                    return
                }
                if (n <= 0) { Thread.sleep(100); continue }
                if (silenced == true) continue
                if (recovery.hadFailure) onDeaf(null)
                recovery.receivedSound()
                val d = dictation
                tape?.feed(buf, n, awake = d != null)
                if (d != null) d.feed(buf, n) else stream.feed(buf, n)
            }
        } catch (e: RuntimeException) {
            note("ears: microphone capture failed: ${e.javaClass.simpleName}")
            onDeaf(MicWatch.Reason.READ_FAILED)
        } finally {
            runCatching { rec.stop() }; aec?.release(); ns?.release(); rec.release(); recognizer?.close()
        }
    }
}
