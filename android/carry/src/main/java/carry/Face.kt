package carry

/** What the eyes show. Which state shows which: [State]. */
enum class Look { ASLEEP, READY, LISTENING, TRANSCRIBING, UNDERSTOOD, WAITING, THINKING, ACTING, CHECKING, DONE, UNSURE, REFUSED, FAILED, STOPPING, STOPPED }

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
