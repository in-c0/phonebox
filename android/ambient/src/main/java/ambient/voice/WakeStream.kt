package ambient.voice

import org.json.JSONObject

/** The recogniser as the wake loop sees it (Vosk on the phone, desktop Vosk in the benchmark). */
interface Asr {
    /** Feed PCM; true when an utterance was finalised (then [result] holds it). */
    fun accept(buf: ShortArray, n: Int): Boolean
    fun result(): String
    fun partial(): String
    /** Force the current utterance out (used 3 s after a name to judge what followed it). */
    fun flush(): String
}

/**
 * The always-on wake loop without the microphone: a wake name in a *partial* result starts a provisional
 * wake at once; the words from up to ~6 s before to 3 s after are then handed to [onWindow] for
 * [WakeVerifier]. Shared by the phone (Ears) and the offline benchmark so both run the same code.
 */
class WakeStream(
    private val asr: Asr,
    private val profiles: () -> List<Profile>,
    private val selfSpeaking: () -> Boolean,
    private val onProvisional: (Profile) -> Unit,
    private val onWindow: (Profile, WakeWindow) -> Unit,
    private val heard: (String) -> Unit = {},
    private val rate: Int = 16_000,
    /**
     * Second trigger, independent of the spotter: a short burst of speech clearly louder than the room right after a
     * pause (someone near the phone starting to talk, over a TV). No sound is played; the window goes to the confirmer,
     * which wakes only if it hears a name. Null = off.
     */
    private val onQuiet: ((WakeWindow) -> Unit)? = null,
) {
    var audioSec = 0.0; private set
    private val recent = ArrayDeque<Word>()
    private var pending: Pending? = null
    private var speakingSeen = false
    private val ring = ShortArray(rate * 8) // last 8 s of audio, for the free transcription after an accepted wake
    private var ringPos = 0L

    private data class Pending(val profile: Profile, val at: Double, val speaking: Boolean)
    private var bg = Double.NaN     // room level, dBFS (fast down, slow up); first frame seeds it
    private var quiet = 0.0         // seconds since the level last rose above the room
    private var onsetAt: Double? = null
    private var quietEndedAt = -100.0
    private var quietLen = 0.0
    private var lastOnset = -100.0

    fun feed(buf: ShortArray, n: Int) {
        if (n <= 0) return
        audioSec += n / rate.toDouble()
        for (i in 0 until n) ring[((ringPos + i) % ring.size).toInt()] = buf[i]
        ringPos += n
        if (selfSpeaking()) speakingSeen = true
        if (onQuiet != null) onset(buf, n)
        val final = asr.accept(buf, n)
        if (final) addWords(asr.result())
        if (pending == null) {
            // a name inside an utterance that just finalised counts too (short calls can end before a partial shows it)
            val text = if (final) recent.takeLast(12).joinToString(" ") { it.text } else JSONObject(asr.partial()).optString("partial")
            val p = if (text.isNotEmpty() && !selfSpeaking()) WakeVerifier.partialHit(text, profiles()) else null
            if (p != null) { pending = Pending(p, audioSec, speakingSeen); onProvisional(p) }
        }
        val pd = pending
        if (pd != null && audioSec >= pd.at + WakeVerifier.WINDOW_SEC) {
            if (!final) addWords(asr.flush()) // flush what was said after the name
            val words = recent.filter { it.end >= pd.at - 2 * WakeVerifier.WINDOW_SEC }
            val merged = WakeVerifier.mergeSpelled(words, pd.profile.wakeWords)
            val names = pd.profile.wakeWords.map(Text::norm)
            val hit = merged.lastOrNull { w -> names.any { Text.norm(w.text).startsWith(it) } }
            val hitEnd = hit?.end ?: pd.at
            val window = WakeWindow(pd.profile.id, hit?.start ?: (pd.at - 1), hitEnd, words,
                selfSpeaking = pd.speaking || selfSpeaking(), after = audioSince(hitEnd), around = audioSince((hit?.start ?: (pd.at - 1)) - 0.6), wide = audioSince(audioSec - 6.0))
            pending = null; speakingSeen = false
            recent.clear() // the window is judged once; rejected audio leaves no trace
            onWindow(pd.profile, window)
        }
        val on = onsetAt
        if (on != null && audioSec >= on + ONSET_WINDOW) {
            onsetAt = null
            if (pending == null && !selfSpeaking()) // the spotter didn't fire on it: let the confirmer listen
                onQuiet?.invoke(WakeWindow("?", on, on, emptyList(), selfSpeaking = speakingSeen,
                    around = audioSince(on - 0.3), wide = audioSince(audioSec - 6.0)))
        }
        while (recent.isNotEmpty() && recent.first().end < audioSec - 10) recent.removeFirst()
        if (pending == null && !selfSpeaking()) speakingSeen = false
    }

    private fun onset(buf: ShortArray, n: Int) {
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i] / 32768.0; sum += v * v }
        val db = 10 * Math.log10(sum / n + 1e-12)
        val dt = n / rate.toDouble()
        if (bg.isNaN()) bg = db
        // speech ramps up over a frame or two: the pause counts if it ended at most 0.3 s ago
        val pausedBefore = quiet >= ONSET_QUIET || (audioSec - quietEndedAt <= 0.3 && quietLen >= ONSET_QUIET)
        if (db >= bg + ONSET_DB && pausedBefore && onsetAt == null && pending == null && audioSec - lastOnset >= ONSET_GAP && !selfSpeaking()) {
            onsetAt = audioSec - dt; lastOnset = audioSec
        }
        if (db < bg + 6) quiet += dt else { if (quiet > 0) { quietEndedAt = audioSec; quietLen = quiet }; quiet = 0.0 }
        bg = if (db < bg) 0.7 * bg + 0.3 * db else 0.98 * bg + 0.02 * db
    }

    /** dBFS of [from, to] seconds if still in the ring, else 0 (unknown). */
    private fun levelOf(from: Double, to: Double): Double {
        val a = (from * rate).toLong(); val b = (to * rate).toLong()
        if (b <= a || a < ringPos - ring.size || b > ringPos) return 0.0
        var sum = 0.0
        for (i in a until b) { val v = ring[(i % ring.size).toInt()] / 32768.0; sum += v * v }
        val rms = Math.sqrt(sum / (b - a))
        return if (rms <= 1e-6) -120.0 else 20 * Math.log10(rms)
    }

    private fun audioSince(sec: Double): ShortArray {
        val want = minOf(((audioSec - sec).coerceIn(0.0, ring.size / rate.toDouble() - 0.1) * rate).toLong(), ringPos).toInt()
        return ShortArray(want) { i -> ring[((ringPos - want + i) % ring.size).toInt()] }
    }

    companion object {
        const val ONSET_DB = 10.0      // louder than the room by this much
        const val ONSET_QUIET = 0.4    // after this much relative quiet
        const val ONSET_GAP = 4.0      // at most one candidate per 4 s
        const val ONSET_WINDOW = 2.5   // seconds of audio after the onset handed to the confirmer
    }

    private fun addWords(json: String) {
        val arr = JSONObject(json).optJSONArray("result") ?: return
        val got = (0 until arr.length()).map { i -> arr.getJSONObject(i).let { o -> Word(o.getString("word"), o.getDouble("start"), o.getDouble("end"), o.optDouble("conf", 1.0)) } }
        align(got, audioSec).forEach { recent.addLast(it.copy(level = levelOf(it.start, it.end))) }
        heard(got.joinToString(" ") { it.text })
    }

    /** Vosk word times may restart after a flush; re-anchor a result whose last word ends far from now. */
    private fun align(words: List<Word>, nowSec: Double): List<Word> {
        val last = words.maxOfOrNull { it.end } ?: return words
        val shift = nowSec - last
        return if (shift > 1.5 || shift < -0.5) words.map { it.copy(start = it.start + shift, end = it.end + shift) } else words
    }
}
