package ambient.voice

import kotlin.math.abs
import kotlin.math.log10

/**
 * Says whether the microphone is actually delivering sound. Added after 0.2.10: two sessions on Ji's phone ran for
 * a minute each without a single wake attempt, and the diagnostics could not tell "nobody said a name" from
 * "the microphone gave us nothing" (another app holding it, a failed open). Numbers only, no audio and no words.
 *
 * [note] gets diagnostic lines: a level summary 10, 30 and 60 s after start, then only changes.
 * [onDeaf] gets the reason while the microphone is known not to reach us, null when it is back. Only the two
 * reliable causes are reported there (the system says we are silenced; reads fail); a run of exact zeros is only
 * noted, because a noise suppressor can gate a quiet room to zero.
 */
class MicWatch(private val note: (String) -> Unit, private val onDeaf: (Reason?) -> Unit = {}) {
    enum class Reason { SILENCED_BY_SYSTEM, READ_FAILED }

    private var frames = 0; private var errors = 0; private var results = 0
    private var sumSq = 0.0; private var samples = 0L; private var peak = 0
    private var zeroRun = 0; private var errRun = 0; private var zeroNoted = false
    private var deaf: Reason? = null
    private var nextMark = 0

    /** A recogniser result with at least one word in it (count only). */
    fun heardResult() { results++ }

    /** One 100 ms read. [n] is what AudioRecord.read returned; [silenced] is the system's own flag when known. */
    fun feed(buf: ShortArray, n: Int, silenced: Boolean?) {
        frames++
        if (n <= 0) { errors++; errRun++ } else {
            errRun = 0
            var allZero = true
            for (i in 0 until n) { val v = buf[i].toInt(); if (v != 0) allZero = false; sumSq += v.toDouble() * v; if (abs(v) > peak) peak = abs(v) }
            samples += n
            zeroRun = if (allZero) zeroRun + 1 else 0
        }
        if (zeroRun == ZERO_FRAMES && !zeroNoted) { zeroNoted = true; note("mic: 3 s of exact zeros (frame $frames)") }
        if (zeroRun == 0 && zeroNoted && n > 0) { zeroNoted = false; note("mic: sound again (frame $frames)") }
        val now = when { silenced == true -> Reason.SILENCED_BY_SYSTEM; errRun >= ERR_FRAMES -> Reason.READ_FAILED; else -> null }
        if (now != deaf) { deaf = now; note(if (now == null) "mic: back" else "mic deaf: $now (frame $frames)"); onDeaf(now) }
        if (nextMark < MARKS.size && frames == MARKS[nextMark]) {
            nextMark++
            note("mic ${frames / 10}s: rms ${db(if (samples == 0L) 0.0 else Math.sqrt(sumSq / samples))} peak ${db(peak.toDouble())} dB · read errors $errors · silenced=$silenced · recogniser results $results")
        }
    }

    private fun db(v: Double) = "%.0f".format(20 * log10(v / 32768.0 + 1e-6))

    companion object {
        const val ZERO_FRAMES = 30
        const val ERR_FRAMES = 10
        val MARKS = intArrayOf(100, 300, 600)
    }
}

/** AudioRecord's dead object cannot be used again. Short stalls don't warrant reopening it. */
internal class CaptureRecovery {
    private var misses = 0
    private var backoff = 250L
    var hadFailure = false; private set

    fun shouldReopen(read: Int, deadObject: Boolean): Boolean {
        misses = if (read > 0) 0 else misses + 1
        return deadObject || misses >= MicWatch.ERR_FRAMES
    }

    fun retryDelayMs(): Long {
        misses = 0
        hadFailure = true
        return backoff.also { backoff = (backoff * 2).coerceAtMost(1000L) }
    }

    fun receivedSound() {
        hadFailure = false
        backoff = 250L
    }
}
