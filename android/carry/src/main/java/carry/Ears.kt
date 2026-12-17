package carry

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.log10

/** Records one command: from the button press to a short silence. The microphone is open only during this call. */
object Ears {
    const val RATE = 16_000
    private const val VOICE = 35    // frames of speech that tell the language: 0.7 s
    private const val PAUSE = 10    // quiet frames before reading starts: 0.2 s
    private const val DRAFT = 30    // frames of new speech between two captions: 0.6 s
    private const val SURE = 15     // quiet frames before a whole command may end listening: 0.3 s
    /** How loud the microphone is right now, 0 to 1, and whether it has heard speech in this command. */
    @Volatile var level = 0f; private set
    @Volatile var heard = false; private set
    data class Heard(val pcm: FloatArray, val speechEndNs: Long)

    @SuppressLint("MissingPermission")
    fun listen(stopped: () -> Boolean, reader: Reader.Session, open: () -> Unit = {}, maxMs: Int = 10_000, quietMs: Int = 600): Heard? {
        val frame = RATE / 50 // 20 ms
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val all = ShortArray(RATE / 1000 * maxMs); var n = 0
        val gate = Endpoint(quietMs / 20); var end = 0L; var peak = -100.0; var low = 0.0
        level = 0f; heard = false
        try {
            rec.startRecording(); open()
            while (n + frame <= all.size && !stopped()) {
                val k = rec.read(all, n, frame); if (k <= 0) break
                n += k
                val db = level(all, n - k, k); peak = maxOf(peak, db); if (db > -95) low = minOf(low, db)
                val over = gate.feed(db); level = ((db + 60) / 40).coerceIn(0.0, 1.0).toFloat(); heard = gate.spoke
                if (gate.loudNow) { end = System.nanoTime(); if (gate.voiced == VOICE) reader.voice(floats(all, n)); if (gate.spoke && gate.voiced >= VOICE && gate.voiced % DRAFT == 0) reader.draft(floats(all, n)) }
                if (over) break
                if (gate.spoke && gate.quiet == PAUSE) reader.pause(floats(all, n), end)
                if (gate.spoke && gate.quiet >= SURE && reader.enough(end)) break
                if (!gate.spoke && n > RATE * 4) return null // nobody spoke
            }
        } finally { runCatching { rec.stop() }; rec.release(); Diary.add("MIC ${n * 1000 / RATE} ms, quietest ${low.toInt()} dB, loudest ${peak.toInt()} dB, speech: ${gate.spoke}") }
        if (stopped() || !gate.spoke) return null
        return Heard(floats(all, n), end)
    }
    private fun floats(a: ShortArray, n: Int) = FloatArray(n) { a[it] / 32768f }
    private fun level(a: ShortArray, from: Int, n: Int): Double {
        var s = 0.0; for (i in from until from + n) { val v = a[i] / 32768.0; s += v * v }
        return 10 * log10(s / n + 1e-10)
    }
}

/**
 * Speech is 9 dB above the quietest the room has been, and within 15 dB of how loud the speaker has been. Done after
 * [quietFrames] quiet frames that follow speech. Pure silence is the microphone starting, not the room.
 */
class Endpoint(private val quietFrames: Int) {
    private var floor = -35.0; private var voice = -60.0; private var loud = 0
    var quiet = 0; private set
    var voiced = 0; private set            // frames of speech in all
    var spoke = false; private set
    var loudNow = false; private set
    fun feed(db: Double): Boolean {
        if (db > -80) floor = if (db < floor) db else floor + 0.02
        loudNow = db > maxOf(floor + 9, voice - 15, -60.0)
        if (loudNow) { voice += (db - voice) * 0.1; loud++; voiced++; quiet = 0; if (loud >= 5) spoke = true } else { quiet++; if (!spoke) loud = 0 }
        return spoke && quiet >= quietFrames
    }
}
