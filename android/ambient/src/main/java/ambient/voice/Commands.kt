package ambient.voice

sealed class SettingChange {
    object PitchUp : SettingChange()
    object PitchDown : SettingChange()
    object Faster : SettingChange()
    object Slower : SettingChange()
    object NextVoice : SettingChange()
    data class Language(val lang: String) : SettingChange()
}

sealed class Cmd {
    /** Explicit send word at the very end of an utterance; [tail] = words before it in the same breath. */
    data class Send(val tail: String) : Cmd()
    /** Discard the draft and sleep. */
    object Cancel : Cmd()
    /** Sleep, keep the draft. */
    object Sleep : Cmd()
    data class Setting(val change: SettingChange) : Cmd()
    object Confirm : Cmd()
    object Revert : Cmd()
    object Time : Cmd()
    data class Weather(val dayOffset: Int) : Cmd()
    data class Dictate(val text: String) : Cmd()
    /** Hand the conversation to another assistant: a named one, or the next one when [toId] is null. */
    data class Switch(val toId: String?) : Cmd()
}

/**
 * Rule-based reflexes for stage 1. Anything not clearly a reflex is dictation, which only leaves the
 * phone after an explicit send word. Ambiguity therefore costs nothing but a draft line.
 */
object Commands {
    /** Owner's words (CVF #1195): "Trigger Send", "메시지 전송". Must end the utterance. */
    val SEND_PHRASES = listOf("메시지 전송", "메세지 전송", "트리거 센드", "trigger send", "send message")

    private val currentTimeQuestion = Regex(
        "(?:(?:지금|현재) )?몇 ?시(?:야|예요|에요|죠|인가요|니|입니까)?" +
            "|(?:지금|현재) 시간(?:이야|은|이| 알려줘)?" +
            "|(?:what time(?: is it(?: now)?)?|(?:the )?current time)"
    )

    private fun has(t: String, vararg keys: String) = keys.any { t.contains(it) }
    private fun isAny(t: String, vararg keys: String) = keys.any { t == it }

    fun parse(raw: String, confirming: Boolean = false): Cmd {
        val t = Text.norm(raw)
        if (t.isEmpty()) return Cmd.Dictate("")

        for (p in SEND_PHRASES) {
            if (t == p || t.endsWith(" $p")) {
                val tailNorm = t.removeSuffix(p).trim()
                // keep original casing/punctuation for the tail where possible
                return Cmd.Send(if (tailNorm.isEmpty()) "" else stripSendPhrase(raw, p).ifBlank { tailNorm })
            }
        }
        val n = Text.words(t).size

        if (n <= 3 && (isAny(t, "취소", "그만", "cancel", "never mind", "nevermind", "취소해", "취소해줘", "다 지워") || t.startsWith("취소 "))) return Cmd.Cancel
        if (n <= 4 && (has(t, "잘 자", "잘자", "들어가", "go to sleep", "goodbye", "이제 그만", "그만해", "그만 들어") || isAny(t, "bye", "꺼져", "쉬어"))) return Cmd.Sleep

        if (n <= 5) {
            if (has(t, "speak in english", "english please", "영어로")) return Cmd.Setting(SettingChange.Language("en"))
            if (has(t, "speak in korean", "speak korean", "korean please", "한국어로", "한국말로")) return Cmd.Setting(SettingChange.Language("ko"))
            if (has(t, "목소리 바꿔", "다른 목소리", "change your voice", "change voice", "different voice", "목소리 변경")) return Cmd.Setting(SettingChange.NextVoice)
            if (has(t, "낮게", "낮춰", "굵게", "저음", "lower", "deeper")) return Cmd.Setting(SettingChange.PitchDown)
            if (has(t, "높게", "높여", "얇게", "하이톤", "higher")) return Cmd.Setting(SettingChange.PitchUp)
            if (has(t, "빠르게", "빨리 말", "faster", "speed up")) return Cmd.Setting(SettingChange.Faster)
            if (has(t, "천천히", "느리게", "slower", "slow down")) return Cmd.Setting(SettingChange.Slower)
        }
        if (confirming && n <= 3) {
            if (isAny(t, "아니", "아니야", "원래대로", "돌려놔", "되돌려", "no", "revert", "undo", "별로")) return Cmd.Revert
            if (isAny(t, "좋아", "응", "어", "그래", "됐어", "딱 좋아", "좋네", "ok", "okay", "good", "perfect", "yes", "yeah", "nice")) return Cmd.Confirm
        }
        if (n <= 6 && (has(t, "바꿔", "바꾸", "switch to", "change model", "불러줘") && has(t, "모델", "다른", "자비스", "클로드", "지피티", "지피트", "쥐피티", "메타", "gpt", "claude", "jarvis", "meta", "switch"))) {
            val target = mapOf("자비스" to "jarvis", "jarvis" to "jarvis", "클로드" to "claude", "claude" to "claude",
                "지피티" to "gpt", "지피트" to "gpt", "쥐피티" to "gpt", "gpt" to "gpt", "메타" to "meta", "meta" to "meta").entries.firstOrNull { t.contains(it.key) }?.value
            return Cmd.Switch(target)
        }
        if (currentTimeQuestion.matches(t)) return Cmd.Time
        if (n <= 6 && has(t, "날씨", "비 와", "비와", "비 올", "우산", "weather", "rain")) {
            return Cmd.Weather(if (has(t, "내일", "tomorrow")) 1 else 0)
        }
        return Cmd.Dictate(raw.trim())
    }

    private fun stripSendPhrase(raw: String, phrase: String): String {
        val i = raw.lowercase().lastIndexOf(phrase.substringBefore(' '))
        return (if (i > 0) raw.substring(0, i) else "").trim().trimEnd(',', '.', '!', '?', '，', '。')
    }
}
