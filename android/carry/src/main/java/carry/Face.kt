package carry

import kotlin.math.PI
import kotlin.math.sin

/** What the eyes show. [holdMs] is how long a result stays before the eyes go back to READY. */
enum class Look(val holdMs: Long = 0) { ASLEEP, READY, LISTENING, TRANSCRIBING, THINKING, ACTING, DONE(1200), REFUSED(1200), FAILED(1200), STOPPED(400) }

/** Everything that has to be true before Carry can hold a conversation. */
data class Facts(val mic: Boolean, val notes: Boolean, val hands: Boolean, val models: Boolean, val fetching: Boolean, val fetchLine: String, val brain: Boolean, val ears: Boolean,
                 val loading: Boolean, val loadError: String?, val plan: Plan, val loadSeconds: Long = 0)
enum class Fix(val label: String) { ALLOW_MIC("Allow microphone"), ALLOW_NOTES("Allow notifications"), ACCESSIBILITY("Enable accessibility"), DOWNLOAD("Download models (3.4 GB)"), WAKE("Wake up"), RETRY("Retry") }
data class Asleep(val reason: String, val note: String = "", val fix: Fix? = null)

object Health {
    /** The first check that fails, or null when all pass. The eyes are open only on null. */
    fun asleep(f: Facts): Asleep? = when {
        !f.mic -> Asleep("Microphone access needed", fix = Fix.ALLOW_MIC)
        !f.notes -> Asleep("Notifications are off", "Answers could not be shown over other apps", Fix.ALLOW_NOTES)
        !f.hands -> Asleep("Accessibility is off", fix = Fix.ACCESSIBILITY)
        !f.models && f.fetching -> Asleep("Downloading models", f.fetchLine)
        !f.models -> Asleep("Models not downloaded", f.fetchLine, Fix.DOWNLOAD)
        !f.plan.mayThink -> Asleep("Phone is too hot", "Waiting until it cools")
        f.loading -> Asleep("Model loading", "Carry wakes up when it is ready · ${f.loadSeconds} s")
        f.loadError != null -> Asleep("Model failed to load", f.loadError, Fix.RETRY)
        !f.brain && f.plan.mode == Mode.SAVER && !f.plan.keepModel -> if (f.plan.lowMemory) Asleep("Other apps need the memory", fix = Fix.RETRY) else Asleep("Model unloaded by battery saver", fix = Fix.WAKE)
        !f.brain || !f.ears -> Asleep("Model not loaded", fix = Fix.RETRY)
        else -> null
    }
}

/** Turns looks into eye settings. All numbers are from design/CARRY-EYES.md. */
class Face(val eyes: RoboEyes = RoboEyes()) {
    private var look: Look? = null; private var wokeAt = -1L; private var last = -1L
    var reduced = false
    fun size(sideways: Boolean) { base = if (sideways) 0.44f else 0.32f; space = if (sideways) 0.29f else 0.12f }
    val shadowX get() = 0.04f * base; val shadowY get() = 0.075f * base
    private var base = 0.44f; private var space = 0.29f

    /** Moves the eyes up to [now]. Returns how far we are between two 20 ms frames. */
    fun step(l: Look, now: Long): Float {
        if (last < 0 || now - last > 400) last = now - RoboEyes.FRAME_MS          // first frame, or back from another app: no catching up
        while (now - last >= RoboEyes.FRAME_MS) { last += RoboEyes.FRAME_MS; aim(l, last); if (reduced) eyes.jump() else eyes.frame(last) }
        return if (reduced) 1f else (now - last) / RoboEyes.FRAME_MS.toFloat()
    }
    private fun aim(l: Look, now: Long) {
        if (l != look) {
            wokeAt = if (look == Look.ASLEEP && l == Look.READY && !reduced) now else -1
            if (!reduced) { if (l == Look.DONE) eyes.laugh(now); if (l == Look.FAILED) eyes.confused(now) }
            look = l
        }
        var mood = Mood.DEFAULT; var high = 1f; var x = 0f; var y = 0f; var wide = 1f; var odd = 0f; var blink: IntRange? = null
        when (l) {
            Look.ASLEEP -> { high = if (reduced) 0.07f else 0.07f + 0.02f * sin(now % 4800 / 4800.0 * 2 * PI).toFloat(); y = 0.06f; wide = 1.12f }
            Look.READY -> { mood = Mood.HAPPY; blink = 4000..7000 }
            Look.LISTENING -> high = 1.15f
            Look.TRANSCRIBING -> { high = 0.55f; y = 0.04f }
            Look.THINKING -> { high = 0.85f; x = 0.25f * base; y = -0.14f * base; odd = 0.18f; blink = 5000..8000 }
            Look.ACTING -> blink = 4000..7000
            Look.DONE -> { mood = Mood.HAPPY; high = 1.1f }
            Look.REFUSED -> { mood = Mood.TIRED; high = 0.6f }
            Look.FAILED -> { mood = Mood.TIRED; high = 0.45f; y = 0.04f }
            Look.STOPPED -> high = 0.35f
        }
        if (wokeAt >= 0) { // a peek, one slow blink, open, then the smile
            val t = now - wokeAt
            if (t < 620) mood = Mood.DEFAULT
            if (t < 260) high = 0.35f else if (t < 400) high = 0.08f
            if (t < 800) blink = null else wokeAt = -1
        }
        eyes.width = base * wide; eyes.height = base * high; eyes.gap = space - base * (wide - 1); eyes.gazeX = x; eyes.gazeY = y; eyes.mood = mood; eyes.curious = odd; eyes.blinkMs = if (reduced) null else blink
    }
}
