package ambient.voice

/** Where an assistant's thinking happens. Phone-local work (time, weather, settings) never needs a brain. */
enum class Brain {
    /** Claude Code on Ji's always-on Mac, signed in with her Pro plan (CLI, not the API). */
    CLAUDE_MAC,
    /** The ChatGPT runner on the same Mac, if the bridge has it configured. */
    GPT_MAC,
    /** An open-weight model; not wired in stage 1, so it fails out loud. */
    OPEN_MODEL,
}

data class Voice(
    val pitch: Float = 1f,
    val rate: Float = 1f,
    val lang: String = "ko",
    /** Index into the TTS engine's voices for [lang]; -1 = engine default. */
    val voiceIndex: Int = -1,
) {
    fun clamp() = copy(pitch = pitch.coerceIn(0.5f, 2f), rate = rate.coerceIn(0.5f, 2f))
}

/** One intelligence the owner can call by name: brain, voice, persona. */
data class Profile(
    val id: String,
    val display: String,
    val wakeWords: List<String>,
    val brain: Brain,
    val voice: Voice,
    val persona: String,
)

object Profiles {
    val DEFAULTS: List<Profile> = listOf(
        Profile("jarvis", "자비스", listOf("자비스", "jarvis"), Brain.CLAUDE_MAC, Voice(pitch = 0.85f, rate = 1f),
            "Calm, dry-witted butler. Short spoken answers. Calls the owner Ji."),
        Profile("claude", "클로드", listOf("클로드", "claude"), Brain.CLAUDE_MAC, Voice(pitch = 1f, rate = 1f),
            "Thoughtful and direct. Short spoken answers."),
        Profile("gpt", "지피티", listOf("지피티", "쥐피티", "gpt"), Brain.GPT_MAC, Voice(pitch = 1.15f, rate = 1.05f),
            "Upbeat and quick. Short spoken answers."),
        Profile("meta", "메타", listOf("메타", "meta"), Brain.OPEN_MODEL, Voice(pitch = 0.95f, rate = 0.95f),
            "Open-weight model."),
    )

    /** Every wake word, for the keyword-spotting grammar. */
    fun grammar(profiles: List<Profile>): List<String> = profiles.flatMap { it.wakeWords }.distinct()

    fun byWord(profiles: List<Profile>, word: String): Profile? {
        val w = Text.norm(word)
        return profiles.firstOrNull { p -> p.wakeWords.any { Text.norm(it) == w } }
    }
}
