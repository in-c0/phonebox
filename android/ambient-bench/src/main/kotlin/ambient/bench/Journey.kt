package ambient.bench

import ambient.SessionBook
import ambient.voice.Asr
import ambient.voice.Conductor
import ambient.voice.Confirmer
import ambient.voice.Eta
import ambient.voice.Fx
import ambient.voice.Availability
import ambient.voice.Phase
import ambient.voice.Profiles
import ambient.voice.Segmenter
import ambient.voice.SpeechSpans
import ambient.voice.TextVerifier
import ambient.voice.Verdict
import ambient.voice.WakeGrammar
import ambient.voice.WakeStream
import ambient.voice.WakeVerifier
import ambient.voice.WhisperRun
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.text.Normalizer
import java.util.Random
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Replays user journeys through the app's own code, end to end, as one continuous microphone stream:
 * asleep (WakeStream + Vosk) → provisional wake → WakeVerifier (Whisper) → Conductor → awake (Segmenter → Silero VAD →
 * SpeechSpans → Whisper) → draft. Same Kotlin classes, models and whisper.cpp commit as the phone.
 *
 * What it is not: a phone. The microphone, Android's audio effects, the update installer and the real speaker are not
 * exercised, the service glue (AmbientService.apply / setListening) is re-stated here in ~40 lines, transcription is
 * instant instead of taking 1–2 s, and our own voice is modelled as a time window with no sound. A pass here is
 * "replay pass", never a device pass.
 *
 * usage: journey <journey.json> <clips dir> <out record.json> [fillers]   env: VOSK_MODEL WHISPER_CLI WHISPER_MODEL VAD_PROBS VAD_MODEL
 * Exit code 1 when any case misses its expectation.
 */
fun main(args: Array<String>) {
    val spec = JSONObject(File(args[0]).readText()); val clips = File(args[1]); val out = File(args[2])
    val grammar = WakeGrammar.json(File(args.getOrNull(3) ?: "ambient/src/main/assets/wake-fillers.txt").readLines())
    fun env(k: String) = System.getenv(k) ?: error("$k not set (run ambient-bench/journey/setup.sh)")
    val tools = Tools(env("WHISPER_CLI"), env("WHISPER_MODEL"), env("VAD_PROBS"), env("VAD_MODEL"))
    LibVosk.setLogLevel(LogLevel.WARNINGS)
    val model = Model(env("VOSK_MODEL"))
    val cases = JSONObject(); var failed = 0; var knownFails = 0
    // -Ptape=<file.raw>: replay one phone recording and print what the current code does with it (no expectations).
    // The output contains what was said: read it in the session, never commit or quote it.
    args.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { tape ->
        val c = JSONObject().put("id", "tape").put("task", tape).put("tape", tape).put("expect", JSONObject())
        runCase(c, clips, model, grammar, tools).events.forEach(::println); model.close(); return
    }
    val list = spec.getJSONArray("cases")
    for (i in 0 until list.length()) {
        val c = list.getJSONObject(i)
        val r = runCase(c, clips, model, grammar, tools)
        val misses = judge(c.getJSONObject("expect"), r)
        // "known": a failure already written down with its reason. It is printed every run and does not block, so the
        // gate is a ratchet: nothing that passes today may fail tomorrow. A known case that passes says so.
        val known = c.optString("known", "")
        if (misses.isNotEmpty() && known.isEmpty()) failed++
        if (misses.isNotEmpty() && known.isNotEmpty()) knownFails++
        println((if (misses.isEmpty()) (if (known.isEmpty()) "PASS " else "FIXED (remove \"known\") ") else if (known.isEmpty()) "FAIL " else "KNOWN FAIL ") + c.getString("id") + " · woke=${r.woke}" + (r.wakeSec?.let { " after ${"%.1f".format(it)}s" } ?: "") +
            " · draft=\"${r.draft}\"" + (if (misses.isEmpty()) "" else " · " + misses.joinToString("; ")))
        cases.put(c.getString("id"), JSONObject().put("woke", r.woke).put("wake_sec", r.wakeSec ?: JSONObject.NULL).put("transcript", r.draft)
            .put("asleep_at_end", r.asleepAtEnd).put("pass", misses.isEmpty()).put("known", known).put("misses", JSONArray(misses))
            .put("note", c.getString("task")).put("events", JSONArray(r.events)))
    }
    model.close()
    out.absoluteFile.parentFile?.mkdirs()
    out.writeText(JSONObject().put("journey", spec.getString("id")).put("kind", "DESKTOP_REPLAY").put("surface", "JVM_REPLAY")
        .put("device", "none: desktop replay of the app's Kotlin pipeline; microphone, Android audio and updater not exercised")
        .put("cases", cases).put("failed", failed).put("known_failures", knownFails).toString(1))
    println(if (failed == 0) "REPLAY PASS: ${list.length() - knownFails} of ${list.length()} cases, $knownFails known failures — not a device pass" else "REPLAY FAIL: $failed new failures of ${list.length()} cases")
    if (failed > 0) System.exit(1)
}

class Result(val woke: Boolean, val wakeSec: Double?, val draft: String, val asleepAtEnd: Boolean, val events: List<String>)

fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFC).filter { it.isLetterOrDigit() }.lowercase()

fun judge(e: JSONObject, r: Result): List<String> {
    val m = ArrayList<String>()
    if (e.has("woke") && e.getBoolean("woke") != r.woke) m += "expected woke=${e.getBoolean("woke")}"
    if (e.has("wake_within_sec") && (r.wakeSec == null || r.wakeSec > e.getDouble("wake_within_sec"))) m += "expected awake within ${e.getDouble("wake_within_sec")}s of the name, got ${r.wakeSec}"
    if (e.has("transcript_any")) {
        val ok = (0 until e.getJSONArray("transcript_any").length()).any { norm(e.getJSONArray("transcript_any").getString(it)) == norm(r.draft) }
        if (!ok) m += "expected draft ${e.getJSONArray("transcript_any")}, got \"${r.draft}\""
    }
    if (e.has("awake_at_end") && e.getBoolean("awake_at_end") == r.asleepAtEnd) m += "expected awake_at_end=${e.getBoolean("awake_at_end")}"
    return m
}

class Tools(private val cli: String, private val model: String, private val vadProbs: String, private val vadModel: String) {
    /** A tool that cannot run is a broken replay, not "heard nothing": stop instead of reporting empty transcripts. */
    private fun run(vararg a: String): String {
        val p = ProcessBuilder(*a).redirectErrorStream(false).start()
        val err = Thread { p.errorStream.readBytes() }.apply { start() }
        val o = p.inputStream.bufferedReader().readText()
        val rc = p.waitFor(); err.join()
        check(rc == 0) { "${a[0]} exited $rc" }
        return o
    }
    private fun <T> withWav(pcm: ShortArray, f: (String) -> T): T { val t = File.createTempFile("journey", ".wav"); try { writeWav(t, pcm); return f(t.path) } finally { t.delete() } }
    /** Same settings as Whisper.run on the phone; [sns] = wake confirmation, without = dictation. */
    var lastRaw = ""; private set
    fun whisper(pcm: ShortArray, sns: Boolean): String? = withWav(pcm) { w ->
        val a = mutableListOf(cli, "-m", model, "-l", "ko", "-nt", "-np", "-t", "${WhisperRun.THREADS}", "-f", w, "-ac", "${WhisperRun.audioCtx(pcm.size)}", "-nf")
        val prompt = if (sns) TextVerifier.PROMPT else WhisperRun.DICTATION_PROMPT
        if (prompt.isNotEmpty()) a += listOf("--prompt", prompt)
        if (sns) a += "-sns"
        lastRaw = run(*a.toTypedArray()).trim()
        WhisperRun.clean(lastRaw)
    }
    fun vad(pcm: ShortArray): FloatArray = withWav(pcm) { w -> run(vadProbs, vadModel, w).lines().filter { it.isNotBlank() }.map { it.toFloat() }.toFloatArray() }
}

/** The microphone stream of one case: room, optional music, clips at their times. Deterministic. */
fun timeline(c: JSONObject, clips: File): ShortArray {
    // a test recording from the phone (journey/fetch-tapes.sh): the exact samples the phone's pipeline was fed
    if (c.has("tape")) { val b = File(c.getString("tape")).readBytes(); val sb = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer(); return ShortArray(sb.remaining()).also { sb.get(it) } }
    val n = (c.getDouble("length") * 16000).toInt(); val a = DoubleArray(n)
    val room = c.getJSONObject("room"); val rnd = Random(c.getString("id").hashCode().toLong())
    // pink-ish room noise (white through a one-pole low-pass), then scaled to the stated RMS
    var lp = 0.0; var e = 0.0
    for (i in 0 until n) { lp = 0.97 * lp + 0.03 * rnd.nextGaussian(); a[i] = lp; e += lp * lp }
    val g = 10.0.pow(room.getDouble("noise_db") / 20) / sqrt(e / n)
    val gateEnd = (room.optDouble("gated_first_sec", 0.0) * 16000).toInt()
    for (i in 0 until n) a[i] = a[i] * g * (if (i < gateEnd) 0.003 else 1.0) // a noise suppressor holding a quiet room near zero
    c.optJSONObject("music")?.let { m ->
        // non-vocal music: a four-note arpeggio with a soft attack, two partials per note
        val notes = doubleArrayOf(220.0, 277.18, 329.63, 440.0); val amp = 10.0.pow(m.getDouble("db") / 20) * 1.6
        val from = (m.getDouble("from") * 16000).toInt(); val to = minOf(n, (m.getDouble("to") * 16000).toInt())
        for (i in from until to) { val t = (i - from) / 16000.0; val k = (t / 0.4).toInt(); val f = notes[k % 4]; val env = minOf(1.0, (t % 0.4) / 0.03) * (1 - (t % 0.4) / 0.4 * 0.6)
            a[i] += amp * env * (0.7 * sin(2 * PI * f * t) + 0.3 * sin(2 * PI * 2 * f * t)) }
    }
    val ev = c.getJSONArray("events")
    for (k in 0 until ev.length()) {
        val x = ev.getJSONObject(k); val pcm = readWav(File(clips, x.getString("clip")))
        var s = 0.0; pcm.forEach { s += (it / 32768.0).pow(2) }
        val gain = 10.0.pow(x.getDouble("db") / 20) / sqrt(s / pcm.size); val at = (x.getDouble("at") * 16000).toInt()
        for (i in pcm.indices) if (at + i < n) a[at + i] += pcm[i] / 32768.0 * gain
    }
    return ShortArray(n) { (a[it].coerceIn(-1.0, 1.0) * 32767).toInt().toShort() }
}

fun runCase(c: JSONObject, clips: File, model: Model, grammar: String, tools: Tools): Result {
    val pcm = timeline(c, clips)
    var fed = 0L; fun now() = fed / 16
    val events = ArrayList<String>(); fun log(s: String) { events += "${"%.1f".format(fed / 16000.0)}s $s" }
    val conductor = Conductor(Profiles.DEFAULTS, SessionBook(), Eta(), { now() }, { 14 to 5 }, { Availability.OFFLINE })
    var speakingUntil = 0L; val selfSpeaking = { now() < speakingUntil }
    var dictation: Segmenter? = null
    var wokeAt: Double? = null
    val confirmer = object : Confirmer { override fun transcribe(pcm: ShortArray) = tools.whisper(pcm, sns = true) }

    // --- the service glue, restated (AmbientService.apply / setListening) ---
    lateinit var apply: (List<Fx>) -> Unit
    fun setListening(on: Boolean) {
        dictation = if (!on) null else Segmenter(selfSpeaking = selfSpeaking, onDrop = { log("dropped: $it") }) { seg ->
            val probs = tools.vad(seg)
            val speech = SpeechSpans.trim(seg, probs)
            val lv = "cut ${"%.1f".format(seg.size / 16000.0)}s" + " speech ${"%.2f".format(SpeechSpans.speechSec(probs, seg.size))}s"
            if (speech == null) log("skipped (no speech) · $lv") else {
                val t = tools.whisper(speech, sns = false)?.trim().orEmpty().replace(Regex("^[.?!,\\s]+|[\\s]+$"), "")
                if (t.isNotEmpty() && !t.all { it == '?' || it == '.' || it == ' ' }) { log("utterance \"$t\" · $lv"); apply(conductor.utterance(t, echo = false)) }
                else log("dropped (noise/loop) raw=\"${tools.lastRaw.take(120)}\" · $lv")
            }
        }
    }
    apply = { fx -> for (f in fx) when (f) {
        is Fx.Say -> { speakingUntil = now() + 300 + 600 + 120L * f.text.length; log("says \"${f.text}\"") } // TTS start lag + length; no sound is added to the stream
        is Fx.Listen -> setListening(f.on)
        is Fx.Log -> { log(f.line); if (f.line.startsWith("awake") && wokeAt == null) wokeAt = fed / 16000.0 }
        else -> Unit
    } }

    val rec = Recognizer(model, 16000f, grammar).apply { setWords(true) }
    val asr = object : Asr {
        override fun accept(buf: ShortArray, n: Int) = rec.acceptWaveForm(buf, n)
        override fun result(): String = rec.result
        override fun partial(): String = rec.partialResult
        override fun flush(): String = rec.finalResult
    }
    val stream = WakeStream(asr, { conductor.profiles }, selfSpeaking, rate = 16000,
        onProvisional = { p -> log("wake? ${p.id}"); apply(conductor.wake(p.id)) },
        onWindow = { p, w -> val v = WakeVerifier.judge(w, p, confirmer)
            log(if (v is Verdict.Reject) "reject: ${v.reason}" else "accept seed=\"${(v as Verdict.Accept).seed}\""); apply(conductor.verified(v)) },
        heard = { },
        onQuiet = { w -> val v = WakeVerifier.judgeQuiet(w, confirmer); if (v is Verdict.Accept) { log("onset wake ${v.profileId}"); apply(conductor.wakeConfirmed(v)) } })
    val buf = ShortArray(1600); var i = 0
    while (i + 1600 <= pcm.size) {
        System.arraycopy(pcm, i, buf, 0, 1600); i += 1600; fed += 1600
        val d = dictation
        if (d != null) d.feed(buf, 1600) else stream.feed(buf, 1600)   // Ears.loop: one microphone owner
        if (fed % 16000 == 0L) apply(conductor.tick())
    }
    rec.close()
    val nameEnd = c.optDouble("name_ends_at", Double.NaN)
    return Result(wokeAt != null, wokeAt?.let { if (nameEnd.isNaN()) it else it - nameEnd }, conductor.draft().orEmpty().trim(), conductor.phase == Phase.SLEEPING, events)
}
