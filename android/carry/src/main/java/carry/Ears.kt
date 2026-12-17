package carry

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.log10

/** Records one command: from the button press to a short silence. The microphone is open only during this call. */
object Ears {
    const val RATE = 16_000
    data class Heard(val pcm: FloatArray, val speechEndNs: Long)

    @SuppressLint("MissingPermission")
    fun listen(stopped: () -> Boolean, maxMs: Int = 10_000, quietMs: Int = 600): Heard? {
        val frame = RATE / 50 // 20 ms
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        val all = ShortArray(RATE / 1000 * maxMs); var n = 0
        val gate = Endpoint(quietMs / 20); var end = 0L
        try {
            rec.startRecording()
            while (n + frame <= all.size && !stopped()) {
                val k = rec.read(all, n, frame); if (k <= 0) break
                n += k
                if (gate.feed(level(all, n - k, k))) break
                if (gate.loudNow) end = System.nanoTime()
                if (!gate.spoke && n > RATE * 4) return null // nobody spoke
            }
        } finally { runCatching { rec.stop() }; rec.release() }
        if (stopped() || !gate.spoke) return null
        return Heard(FloatArray(n) { all[it] / 32768f }, end)
    }
    private fun level(a: ShortArray, from: Int, n: Int): Double {
        var s = 0.0; for (i in from until from + n) { val v = a[i] / 32768.0; s += v * v }
        return 10 * log10(s / n + 1e-10)
    }
}

/** Speech is 9 dB above the quietest the room has been. Done after [quietFrames] quiet frames that follow speech. */
class Endpoint(private val quietFrames: Int) {
    private var floor = -35.0; private var loud = 0; private var quiet = 0
    var spoke = false; private set
    var loudNow = false; private set
    fun feed(db: Double): Boolean {
        floor = if (db < floor) db else floor + 0.02
        loudNow = db > maxOf(floor + 9, -60.0)
        if (loudNow) { loud++; quiet = 0; if (loud >= 5) spoke = true } else { quiet++; if (!spoke) loud = 0 }
        return spoke && quiet >= quietFrames
    }
}
