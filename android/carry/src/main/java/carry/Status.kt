package carry

/** What Carry is doing, in one word. [staysMs]: how long a finished state stays readable; 0 means for as long as it is true. Table: design/CARRY-STATUS.md. */
enum class State(val word: String, val look: Look, val staysMs: Long = 0) {
    ASLEEP("Asleep", Look.ASLEEP, 8_000), WAKING("Waking up", Look.ASLEEP, 8_000), NOT_READY("Not ready", Look.ASLEEP, 8_000), READY("Ready", Look.READY), STARTING("Starting", Look.WAITING), LISTENING("Listening", Look.LISTENING), READING("Recognising", Look.TRANSCRIBING), UNDERSTOOD("Heard", Look.UNDERSTOOD),
    WAITING("Loading", Look.WAITING), THINKING("Thinking", Look.THINKING), MEASURING("Measuring", Look.THINKING), ACTING("Acting", Look.ACTING), CHECKING("Checking", Look.CHECKING), STOPPING("Stopping", Look.STOPPING),
    STOPPED("Stopped", Look.STOPPED, 8_000), DONE("Done", Look.DONE, 5_000), UNSURE("Not confirmed", Look.UNSURE, 12_000), FAILED("Failed", Look.FAILED, 12_000), BLOCKED("Blocked", Look.REFUSED, 12_000);
    /** The owner's words are being taken in: the caption shows them. */
    val talking get() = this == LISTENING || this == READING || this == UNDERSTOOD
    val finished get() = staysMs > 0
    /** Stays as a small reminder after its time, until touched. */
    val lingers get() = this == FAILED || this == BLOCKED || this == UNSURE
    val timed get() = this == STARTING || this == WAITING || this == THINKING || this == MEASURING || this == STOPPING
}
/** The eyes sleep whenever a check fails; the word says which kind it is. */
fun Asleep.state() = when (fix) { Fix.WAKE -> State.ASLEEP; null -> if (reason == "Model loading") State.WAKING else State.NOT_READY; else -> State.NOT_READY }
/** [words]: what the owner said, as recognised. [since]: when this became true, on the clock of [line]. */
data class Status(val state: State, val detail: String = "", val words: String = "", val since: Long = 0) {
    fun over(now: Long) = state.finished && now - since >= state.staysMs
    fun line(now: Long, heard: Boolean = false): String {
        val d = when (state) { State.READY -> "Tap to speak"; State.LISTENING -> if (heard) "Hearing you" else "Say a command"; else -> detail }
        val s = (now - since) / 1000
        return listOf(if (words.isEmpty()) "" else "“$words”", if (state.timed && s >= 1) (if (d.isEmpty()) "$s s" else "$d · $s s") else d).filter { it.isNotEmpty() }.joinToString("\n")
    }
}
