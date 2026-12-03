package ambient.voice

/**
 * Test recording (off unless the owner switches it on): keeps the exact samples the pipeline was fed, so a failure on
 * the phone can be replayed on the desktop (ambient-bench/journey) instead of guessed at. Ji agreed 2026-12-03, after
 * three releases were tuned against synthetic room sound that did not match her phone.
 *
 * Two kinds of tape, nothing else ever leaves the phone:
 *  - "start": the first [START_SEC] after listening starts (covers "I called it and nothing happened");
 *  - "wake": from [PRE_SEC] before a wake attempt until [TAIL_SEC] after it is asleep again.
 * A start tape that is awake at its end runs on like a wake tape. Every tape stops at [MAX_SEC].
 */
class TestTape(private val enabled: () -> Boolean, private val rate: Int = 16_000, private val onTape: (Tape) -> Unit) {
    class Tape(val reason: String, val startedAtMs: Long, val pcm: ShortArray)

    private val ring = ShortArray(PRE_SEC * rate); private var ringAt = 0; private var ringFilled = 0
    private var cur: ShortArray? = null; private var len = 0; private var reason = ""; private var startedAt = 0L
    private var first = true; private var asleepRun = 0; private var woke = false

    /** A wake attempt (provisional or confirmed) just happened. */
    @Synchronized fun wake(nowMs: Long = System.currentTimeMillis()) {
        if (!enabled()) return
        if (cur != null) { woke = true; if (!reason.contains("wake")) reason += "+wake"; return }
        begin("wake", nowMs - ringFilled * 1000L / rate)
        // pre-roll, oldest first
        val n = ringFilled; val start = (ringAt - n + ring.size) % ring.size
        for (i in 0 until n) cur!![len++] = ring[(start + i) % ring.size]
        woke = true
    }

    /** One microphone read, exactly as the pipeline got it. [awake] = dictation owns the microphone. */
    @Synchronized fun feed(buf: ShortArray, n: Int, awake: Boolean, nowMs: Long = System.currentTimeMillis()) {
        if (n <= 0) return
        if (!enabled()) { cur = null; first = false; return }
        if (first) { first = false; begin("start", nowMs) }
        for (i in 0 until n) { ring[ringAt] = buf[i]; ringAt = (ringAt + 1) % ring.size }
        ringFilled = minOf(ring.size, ringFilled + n)
        val c = cur ?: return
        val take = minOf(n, c.size - len); System.arraycopy(buf, 0, c, len, take); len += take
        asleepRun = if (awake) 0 else asleepRun + n
        val startDone = len >= START_SEC * rate
        val done = len >= c.size ||
            (reason == "start" && startDone) ||
            (woke && !awake && asleepRun >= TAIL_SEC * rate && (reason == "wake" || startDone))
        if (done) { val t = Tape(reason, startedAt, c.copyOf(len)); cur = null; onTape(t) }
    }

    /** Listening stopped: hand over what there is. */
    @Synchronized fun close() { val c = cur ?: return; cur = null; if (len >= rate) onTape(Tape("$reason+stop", startedAt, c.copyOf(len))) }

    private fun begin(why: String, at: Long) { cur = ShortArray(MAX_SEC * rate); len = 0; reason = why; startedAt = at; asleepRun = 0; woke = false }

    companion object {
        const val PRE_SEC = 8
        const val START_SEC = 90
        const val TAIL_SEC = 3
        const val MAX_SEC = 180
    }
}
