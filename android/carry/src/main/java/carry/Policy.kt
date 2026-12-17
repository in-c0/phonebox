package carry

enum class Mode { ACTIVE, IDLE, SAVER }
enum class Choice { AUTO, SAVER }

/** Everything the mode depends on. woken: the owner pressed Wake up, which holds the model until a minute without use. thermal is PowerManager's 0 (none) to 6 (shutdown). */
data class Conditions(val batteryPct: Int, val charging: Boolean, val powerSave: Boolean, val thermal: Int, val lowMemory: Boolean,
                      val busy: Boolean, val sinceCommandMs: Long, val choice: Choice = Choice.AUTO, val woken: Boolean = false)

/** keepModel/keepSpeech: stay loaded between commands. mayThink: the model may run now. */
data class Plan(val mode: Mode, val keepModel: Boolean, val keepSpeech: Boolean, val mayThink: Boolean, val threads: Int, val why: String, val lowMemory: Boolean = false)

/**
 * Staying loaded costs RAM, not battery; running costs battery and heat. So Idle keeps both models loaded and does no
 * work at all, and only low battery, heat, or real memory pressure gives the memory back.
 */
object Policy {
    const val ACTIVE_MS = 60_000L
    const val LOW_BATTERY = 20
    fun plan(c: Conditions, cores: Int = 5): Plan {
        if (c.thermal >= 4) return Plan(Mode.SAVER, false, false, false, 2, "phone is too hot")
        if (c.thermal == 3) return Plan(Mode.SAVER, true, true, false, 2, "phone is hot; direct commands only")
        if (c.lowMemory && !c.busy) return Plan(Mode.SAVER, false, true, true, cores, "other apps need the memory", lowMemory = true)
        val saver = when {
            c.choice == Choice.SAVER -> "you chose Battery Saver"
            c.powerSave -> "the phone's power saving is on"
            c.batteryPct < LOW_BATTERY && !c.charging -> "battery below $LOW_BATTERY%"
            else -> null
        }
        if (saver != null) return Plan(Mode.SAVER, c.busy || c.woken && c.sinceCommandMs < ACTIVE_MS, c.busy || c.sinceCommandMs < ACTIVE_MS, true, 3, saver)
        val threads = if (c.thermal == 2) 3 else cores
        return if (c.busy || c.sinceCommandMs < ACTIVE_MS) Plan(Mode.ACTIVE, true, true, true, threads, "in use") else Plan(Mode.IDLE, true, true, true, threads, "loaded, doing nothing")
    }
}
