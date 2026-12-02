package ambient.bench

import ambient.voice.Asr
import ambient.voice.Profiles
import ambient.voice.Verdict
import ambient.voice.WakeStream
import ambient.voice.WakeVerifier
import ambient.voice.WakeGrammar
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
        val stream = WakeStream(asr, { Profiles.DEFAULTS }, { false },
            onProvisional = { p -> provisional++; events += "wake? ${p.id}" },
            onWindow = { p, w ->
                val v = WakeVerifier.judge(w, p.wakeWords)
                events += (if (v is Verdict.Accept) "accept ${p.id} seed=\"${v.seed}\"" else "reject ${p.id}: ${(v as Verdict.Reject).reason}") +
                    " | " + w.words.joinToString(" ") { "${it.text}(${"%.2f".format(it.conf)} ${"%.2f".format(it.start)}-${"%.2f".format(it.end)} ${"%.0f".format(it.level)}dB)" }
                if (v is Verdict.Accept && accepted == null) accepted = p.id
            },
            heard = { t -> if (t.isNotBlank()) events += "heard: $t" })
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
    val o = JSONObject().put("at", Instant.now().toString()).put("corpus", corpus).put("model", File(modelDir).name).put("grammar", grammar != null)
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
