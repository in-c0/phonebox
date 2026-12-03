package ambient.voice

/**
 * Cuts dictation into utterances on the phone, by loudness against the room: speech starts when a frame is
 * ≥ START_DB above the room, ends after END_SIL s below room + 5 dB (or at MAX_SEC). Each utterance goes to Whisper
 * (on-device) instead of the system recogniser, which on Ji's phone failed with "language unavailable" (error 13)
 * whenever the offline Korean pack was missing. Audio heard while our own voice plays is dropped.
 *
 * Loudness only proposes a stretch of audio; [SpeechSpans] (Silero VAD) then keeps the spoken part. Two things made
 * loudness alone fail on Ji's phone (0.2.7–0.2.9): the room estimate sank without limit in a quiet room, so ordinary
 * room noise counted as "speech" and a cut ran to MAX_SEC; and the estimate was frozen inside a cut, so it never
 * recovered. Now the estimate has a floor and keeps following the sound, slowly, inside a cut.
 */
class Segmenter(
    private val rate: Int = 16_000,
    private val selfSpeaking: () -> Boolean,
    /** Why a stretch was thrown away without reaching [onSegment] (diagnostics). */
    private val onDrop: (String) -> Unit = {},
    private val onSegment: (ShortArray) -> Unit,
) {
    /** Room level (dBFS) the last cut was judged against, for diagnostics. */
    @Volatile var roomDb = Double.NaN; private set
    private var bg = Double.NaN
    private var inSpeech = false
    private var echo = false
    private var silence = 0.0
    private val pre = ShortArray(rate * 3 / 10) // 0.3 s pre-roll so the first syllable isn't clipped
    private var prePos = 0L
    private var cur = ShortArray(rate * 4)
    private var len = 0

    fun reset() { inSpeech = false; len = 0; silence = 0.0 }

    fun feed(buf: ShortArray, n: Int) {
        if (n <= 0) return
        var sum = 0.0
        for (i in 0 until n) { val v = buf[i] / 32768.0; sum += v * v }
        val db = 10 * Math.log10(sum / n + 1e-12)
        val dt = n / rate.toDouble()
        if (bg.isNaN()) bg = maxOf(db, FLOOR_DB)
        if (!inSpeech) {
            if (db >= bg + START_DB && !selfSpeaking()) {
                inSpeech = true; echo = false; silence = 0.0; len = 0
                val p = minOf(prePos, pre.size.toLong()).toInt()
                for (i in 0 until p) append(pre[((prePos - p + i) % pre.size).toInt()])
            } else {
                bg = maxOf(FLOOR_DB, if (db < bg) 0.7 * bg + 0.3 * db else 0.98 * bg + 0.02 * db)
            }
        }
        for (i in 0 until n) pre[((prePos + i) % pre.size).toInt()] = buf[i]
        prePos += n
        if (!inSpeech) return
        if (selfSpeaking()) echo = true
        for (i in 0 until n) append(buf[i])
        silence = if (db < bg + 5) silence + dt else 0.0
        // a steady sound that never drops (fan, TV hum) becomes the room after a few seconds instead of one endless cut
        if (db > bg) bg += (db - bg) * IN_CUT_RISE
        if (silence >= END_SIL || len >= rate * MAX_SEC) {
            val seg = cur.copyOf(len)
            inSpeech = false; len = 0; roomDb = bg
            if (echo) onDrop("own voice was playing (${"%.1f".format(seg.size / rate.toDouble())}s)")
            else if (seg.size >= rate * MIN_SEC) onSegment(seg)
        }
    }

    private fun append(s: Short) {
        if (len == cur.size) cur = cur.copyOf(cur.size * 2)
        cur[len++] = s
    }

    companion object {
        const val START_DB = 8.0
        const val END_SIL = 0.8
        const val MAX_SEC = 15
        const val MIN_SEC = 0.35
        /** The room is never assumed quieter than this (dBFS); a noise suppressor can gate silence far below it. */
        const val FLOOR_DB = -62.0
        /** Per 100 ms frame inside a cut: the room estimate closes 3 % of the gap to a louder sound (a steady noise 20 dB over the room ends the cut after ≈5 s). */
        const val IN_CUT_RISE = 0.03
    }
}
