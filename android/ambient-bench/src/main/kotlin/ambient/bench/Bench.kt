package ambient.bench

import ambient.voice.Asr
import ambient.voice.Profiles
import ambient.voice.Verdict
import ambient.voice.WakeStream
import ambient.voice.WakeVerifier
import ambient.voice.WakeGrammar
import ambient.voice.Confirmer
import ambient.voice.TextVerifier
import ambient.voice.WhisperRun
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.Instant

/**
 * usage: bench <model-dir> <corpus-dir> <out bench.json>
 * corpus-dir/manifest.jsonl: {"file":"a.wav","category":"address|mention|noise","expect":"jarvis"}  (16 kHz mono s16 wav)
 * Metrics: address_accept (right assistant accepted), mention_reject (no accept), noise_wakes_per_hour (accepts per hour of noise audio),
 * provisional_* for the diagnosis. Every clip runs in a fresh recogniser so clips don't leak into each other.
 */
fun main(args: Array<String>) {
    val (modelDir, corpusDir, out) = args
    // same grammar the phone uses (android/ambient/src/main/assets/wake-fillers.txt); "free" = no grammar (baseline)
    val fillersPath = args.getOrNull(3) ?: "ambient/src/main/assets/wake-fillers.txt"
    val grammar = if (fillersPath == "free") null else WakeGrammar.json(File(fillersPath).readLines())
    // optional second stage: env WHISPER_CLI + WHISPER_MODEL (same model file the phone downloads)
    val confirmer: Confirmer? = System.getenv("WHISPER_CLI")?.let { cli -> WhisperCli(cli, System.getenv("WHISPER_MODEL")!!) }
    LibVosk.setLogLevel(LogLevel.WARNINGS)
    val model = Model(modelDir)
    val rows = File(corpusDir, "manifest.jsonl").readLines().filter { it.isNotBlank() }.map(::JSONObject)
    val results = JSONArray()
    var addrN = 0; var addrOk = 0; var addrProv = 0; var menN = 0; var menRej = 0; var noiseSec = 0.0; var noiseWakes = 0; var noiseProv = 0
    val digest = MessageDigest.getInstance("SHA-256")
    for (r in rows) {
        val wav = File(corpusDir, r.getString("file"))
        val pcm = readWav(wav); digest.update(wav.readBytes())
        val rec = (if (grammar != null) Recognizer(model, 16000f, grammar) else Recognizer(model, 16000f)).apply { setWords(true) }
        val asr = object : Asr {
            override fun accept(buf: ShortArray, n: Int) = rec.acceptWaveForm(buf, n)
            override fun result(): String = rec.result
            override fun partial(): String = rec.partialResult
            override fun flush(): String = rec.finalResult
        }
        val events = ArrayList<String>(); var accepted: String? = null; var provisional = 0
        val stream = WakeStream(asr, { Profiles.DEFAULTS }, { false }, rate = 16000,
            onProvisional = { p -> provisional++; events += "wake? ${p.id}" },
            onWindow = { p, w ->
                val v = WakeVerifier.judge(w, p, confirmer)
                events += (if (v is Verdict.Accept) "accept ${p.id} seed=\"${v.seed}\"" else "reject ${p.id}: ${(v as Verdict.Reject).reason}") +
                    " | " + w.words.joinToString(" ") { "${it.text}(${"%.2f".format(it.conf)} ${"%.2f".format(it.start)}-${"%.2f".format(it.end)} ${"%.0f".format(it.level)}dB)" }
                if (v is Verdict.Accept && accepted == null) accepted = v.profileId ?: p.id
            },
            heard = { t -> if (t.isNotBlank()) events += "heard: $t" },
            onQuiet = if (confirmer == null) null else { w ->
                val v = WakeVerifier.judgeQuiet(w, confirmer)
                events += if (v is Verdict.Accept) "onset accept ${v.profileId} seed=\"${v.seed}\"" else "onset ${(v as Verdict.Reject).reason}"
                if (v is Verdict.Accept && accepted == null) accepted = v.profileId
            })
        val buf = ShortArray(1600); var i = 0
        while (i < pcm.size) { val n = minOf(1600, pcm.size - i); System.arraycopy(pcm, i, buf, 0, n); stream.feed(buf, n); i += n }
        val tail = ShortArray(1600); repeat(40) { stream.feed(tail, tail.size) } // 4 s of silence so every pending window closes
        rec.close()
        val cat = r.getString("category"); val sec = pcm.size / 16000.0
        val ok = when (cat) {
            "address" -> { addrN++; if (provisional > 0) addrProv++; (accepted == r.optString("expect")).also { if (it) addrOk++ } }
            "mention" -> { menN++; (accepted == null).also { if (it) menRej++ } }
            else -> { noiseSec += sec; if (accepted != null) noiseWakes++; if (provisional > 0) noiseProv++; accepted == null }
        }
        results.put(JSONObject().put("file", r.getString("file")).put("category", cat).put("text", r.optString("text")).put("ok", ok).put("accepted", accepted ?: JSONObject.NULL).put("events", JSONArray(events)))
    }
    model.close()
    val metrics = JSONObject()
        .put("address_accept", if (addrN > 0) addrOk.toDouble() / addrN else 0.0)
        .put("mention_reject", if (menN > 0) menRej.toDouble() / menN else 0.0)
        .put("noise_wakes_per_hour", if (noiseSec > 0) noiseWakes / (noiseSec / 3600) else 0.0)
        .put("address_provisional", if (addrN > 0) addrProv.toDouble() / addrN else 0.0)
        .put("noise_provisional_per_hour", if (noiseSec > 0) noiseProv / (noiseSec / 3600) else 0.0)
    val corpus = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
    val o = JSONObject().put("at", Instant.now().toString()).put("corpus", corpus).put("model", File(modelDir).name).put("grammar", grammar != null).put("confirmer", confirmer?.toString() ?: JSONObject.NULL)
        .put("counts", JSONObject().put("address", addrN).put("mention", menN).put("noise_min", noiseSec / 60))
        .put("metrics", metrics).put("results", results)
    File(out).apply { parentFile?.mkdirs() }.writeText(o.toString(1))
    println(metrics.toString())
}

fun readWav(f: File): ShortArray {
    RandomAccessFile(f, "r").use { raf ->
        val all = ByteArray(raf.length().toInt()); raf.readFully(all)
        // find "data" chunk
        var p = 12
        while (p + 8 <= all.size) {
            val id = String(all, p, 4); val len = ByteBuffer.wrap(all, p + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") {
                val sb = ByteBuffer.wrap(all, p + 8, minOf(len, all.size - p - 8)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                return ShortArray(sb.remaining()).also { sb.get(it) }
            }
            p += 8 + len
        }
    }
    error("no data chunk in $f")
}

/** whisper.cpp CLI as the confirmer (desktop stand-in for the phone's JNI build of the same library and model). */
class WhisperCli(private val cli: String, private val model: String) : Confirmer {
    /** WHISPER_FAST=0 runs the old full-30 s settings for an A/B. */
    val fast = System.getenv("WHISPER_FAST") != "0"
    var calls = 0; var nanos = 0L
    override fun toString() = "whisper.cpp " + File(model).name + (if (fast) " fast" else " full") + " ${calls} calls ${if (calls > 0) nanos / calls / 1_000_000 else 0} ms/call"
    override fun transcribe(pcm: ShortArray): String? {
        if (pcm.isEmpty()) return null
        val f = File.createTempFile("win", ".wav")
        try {
            writeWav(f, pcm)
            val args = mutableListOf(cli, "-m", model, "-l", "ko", "-nt", "-np", "-t", "${WhisperRun.THREADS}", "--prompt", TextVerifier.PROMPT, "-f", f.path)
            if (fast) args += listOf("-ac", "${WhisperRun.audioCtx(pcm.size)}", "-nf", "-sns") // same settings as the phone's JNI call
            val t0 = System.nanoTime()
            val p = ProcessBuilder(args)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val out = p.inputStream.bufferedReader().readText()
            val ok = p.waitFor() == 0
            calls++; nanos += System.nanoTime() - t0
            return if (ok) (if (fast) WhisperRun.clean(out.trim()) else out.trim()) else null
        } finally { f.delete() }
    }
}

fun writeWav(f: File, pcm: ShortArray) {
    val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { pcm.forEach { putShort(it) } }.array()
    val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    h.put("RIFF".toByteArray()); h.putInt(36 + data.size); h.put("WAVE".toByteArray()); h.put("fmt ".toByteArray())
    h.putInt(16); h.putShort(1); h.putShort(1); h.putInt(16000); h.putInt(32000); h.putShort(2); h.putShort(16)
    h.put("data".toByteArray()); h.putInt(data.size)
    f.writeBytes(h.array() + data)
}
