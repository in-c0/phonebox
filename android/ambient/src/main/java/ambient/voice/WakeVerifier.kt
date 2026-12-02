package ambient.voice

object Text {
    private val punct = Regex("[\\p{Punct}“”‘’…·「」『』]")
    private val spaces = Regex("\\s+")
    fun norm(s: String): String = spaces.replace(punct.replace(s.lowercase(), " "), " ").trim()
    fun words(s: String): List<String> = norm(s).split(' ').filter { it.isNotEmpty() }
}

/** One recognised word with timing in seconds (recogniser clock) and confidence 0..1. */
data class Word(val text: String, val start: Double, val end: Double, val conf: Double = 1.0,
    /** RMS level of the word's audio in dBFS (0 = unknown). Lets the verifier tell a near voice from a far TV. */
    val level: Double = 0.0)

/**
 * Everything known about a provisional wake: the keyword spotter's hit, a free (ungrammared)
 * transcript of up to 3 s before and after it, whether our own TTS was audible, and how much
 * voiced audio followed the name.
 */
data class WakeWindow(
    val wakeWord: String,
    val hitStart: Double,
    val hitEnd: Double,
    val words: List<Word>,
    val selfSpeaking: Boolean = false,
    val voicedAfterSec: Double = 0.0,
    /** Audio from the end of the name to the end of the window, for a one-off free transcription of what followed. */
    val after: ShortArray = ShortArray(0),
    /** Audio from 0.6 s before the name to the end of the window, for the second-stage [Confirmer]. */
    val around: ShortArray = ShortArray(0),
    /** The last ~6 s, for a retry when the short window comes back garbled or without the name. */
    val wide: ShortArray = ShortArray(0),
)

sealed class Verdict {
    /** [seed] = what the owner already said after the name, to treat as the first utterance. */
    /** [profileId] = who was actually called, when the confirmer heard a different name than the spotter guessed. */
    data class Accept(val seed: String, val profileId: String? = null) : Verdict()
    data class Reject(val reason: String) : Verdict()
}

/**
 * Decides whether a provisional wake was the owner *addressing* an assistant, or noise:
 * our own voice, the name inside a longer word (메타버스), the name mentioned in running speech
 * ("클로드가 그러는데", "오늘 클로드 써봤는데"), or a hit the free transcript did not hear.
 * Fails closed: anything not clearly an address goes back to sleep and the audio is discarded.
 */
object WakeVerifier {
    const val WINDOW_SEC = 3.0
    private const val MIN_CONF = 0.35
    private const val RUNNING_SPEECH_GAP = 0.35
    private const val MATCH_SLACK = 0.6
    private const val FAR_DB = 6.0
    private const val RUNNING_SPEECH_SEC = 0.25

    /** Vocative endings that still mean "I'm talking to you". */
    private val vocative = listOf("", "야", "아", "씨", "님", "요")
    /** Particles that mean the name is being talked *about*. */
    private val mention = listOf("가", "는", "은", "를", "을", "의", "한테", "에게", "랑", "이랑", "하고", "도", "만", "처럼", "보다", "로", "으로", "이", "이가", "이는", "s", "'s")
    /** Interjections allowed right before the name ("야 클로드", "hey jarvis"). */
    private val openers = setOf("야", "헤이", "헤", "hey", "ok", "okay", "오케이", "저기", "음", "어")

    /**
     * The Korean small Vosk model splits words into morphemes and has no "지피티" in its vocabulary:
     * it hears "지 피 티", "자비 스" or "자비스 야". Glue runs of 2–4 back-to-back tokens back into the
     * name (plus a vocative, if one is glued on) so the rest of the verifier sees one word.
     */
    fun mergeSpelled(words: List<Word>, wakeWords: List<String>): List<Word> {
        val names = wakeWords.map(Text::norm).filter { it.isNotEmpty() }
        val out = ArrayList<Word>(); var i = 0
        loop@ while (i < words.size) {
            for (k in 4 downTo 2) {
                if (i + k > words.size) continue
                val run = words.subList(i, i + k)
                if ((1 until k).any { run[it].start - run[it - 1].end >= 0.25 }) continue
                val joined = run.joinToString("") { Text.norm(it.text) }
                val shorter = run.dropLast(1).joinToString("") { Text.norm(it.text) }
                val name = names.firstOrNull { n -> joined.startsWith(n) && shorter.length < n.length } ?: continue
                if (joined.removePrefix(name) !in vocative) continue
                out += Word(joined, run.first().start, run.last().end, run.minOf { it.conf })
                i += k; continue@loop
            }
            out += words[i]; i++
        }
        return out
    }

    /** Cheap check on a partial (untimed) result, used only to start a *provisional* wake. */
    fun partialHit(partial: String, profiles: List<Profile>): Profile? {
        val squashed = Text.norm(partial).replace(" ", "")
        return profiles.firstOrNull { p -> p.wakeWords.any { squashed.contains(Text.norm(it).replace(" ", "")) } }
            // one jamo off for 3-syllable names ("지피지", "자비수"): the confirmer decides, so recall matters more here
            ?: profiles.firstOrNull { p -> p.wakeWords.any { TextVerifier.fuzzyContains(squashed, Text.norm(it)) } }
    }

    /**
     * Two stages: the spotter's words must look like a call (own voice, confidence, timing), then — when a confirmer
     * is available — an accurate transcript decides address vs mention and supplies what was said after the name.
     */
    fun judge(w: WakeWindow, profile: Profile, confirmer: Confirmer?): Verdict {
        // The grammar spotter's words after the name are fillers, not what was said: never use them as the draft.
        if (confirmer == null) return judge(w, profile.wakeWords).let { if (it is Verdict.Accept) Verdict.Accept("") else it }
        if (w.selfSpeaking) return Verdict.Reject("own voice was playing")
        var text = confirmer.transcribe(w.around) ?: return judge(w, profile, null)
        if (w.wide.size > w.around.size && (text.contains("??") || named(text) == null)) {
            // a short window cut out of TV/room sound often decodes as "???" or misses the call: hear it in context once
            confirmer.transcribe(w.wide)?.let { if (named(it) != null || !it.contains("??")) text = it }
        }
        val v = TextVerifier.judge(text, profile.id)
        if (v is Verdict.Accept) return v
        // the spotter often confuses names (TV, short calls); the transcript says who was really called
        for (other in TextVerifier.variants.keys - profile.id) {
            val o = TextVerifier.judge(text, other)
            if (o is Verdict.Accept) return Verdict.Accept(o.seed, other)
        }
        val reason = (v as Verdict.Reject).reason
        // The confirmer hears everything in the room: words before the name or a garbled/hallucinated transcript can be
        // the TV. Then the spotter's own evidence (timing, loudness: near voice vs far TV) decides. A heard particle or a
        // longer word ("클로드가", "메타버스") stays decisive.
        if (reason == TextVerifier.NOT_HEARD || reason.startsWith(TextVerifier.INSIDE)) {
            val s = judge(w, profile.wakeWords)
            if (s is Verdict.Accept) return Verdict.Accept("")
        }
        return Verdict.Reject("$reason — heard \"${text.take(80)}\"")
    }

    /** A loudness-onset window: wake only if the confirmer clearly hears someone being addressed. */
    fun judgeQuiet(w: WakeWindow, confirmer: Confirmer?): Verdict {
        if (confirmer == null) return Verdict.Reject("no confirmer")
        if (w.selfSpeaking) return Verdict.Reject("own voice was playing")
        var text = confirmer.transcribe(w.around) ?: return Verdict.Reject("confirmer failed")
        if (text.contains("??") && w.wide.size > w.around.size) confirmer.transcribe(w.wide)?.let { text = it }
        for (id in TextVerifier.variants.keys) { val v = TextVerifier.judge(text, id); if (v is Verdict.Accept) return Verdict.Accept(v.seed, id) }
        return Verdict.Reject("onset without a call — heard \"${text.take(60)}\"")
    }

    private fun named(text: String): String? =
        TextVerifier.variants.keys.firstOrNull { TextVerifier.judge(text, it).let { v -> v is Verdict.Accept || (v as Verdict.Reject).reason != TextVerifier.NOT_HEARD } }

    fun judge(w: WakeWindow, wakeWords: List<String>): Verdict {
        if (w.selfSpeaking) return Verdict.Reject("own voice was playing")
        val names = wakeWords.map(Text::norm).filter { it.isNotEmpty() }.sortedByDescending { it.length }
        val inWindow = mergeSpelled(w.words, wakeWords).filter { it.end >= w.hitStart - WINDOW_SEC && it.start <= w.hitEnd + WINDOW_SEC }

        val idx = inWindow.indexOfFirst { word ->
            word.end >= w.hitStart - MATCH_SLACK && word.start <= w.hitEnd + MATCH_SLACK &&
                names.any { Text.norm(word.text).startsWith(it) }
        }
        if (idx < 0) return Verdict.Reject("free transcript did not hear the name")
        val hit = inWindow[idx]
        if (hit.conf < MIN_CONF) return Verdict.Reject("low confidence ${"%.2f".format(hit.conf)}")

        val token = Text.norm(hit.text)
        val name = names.first { token.startsWith(it) }
        val suffix = token.removePrefix(name)
        if (suffix in mention && suffix !in vocative) return Verdict.Reject("name mentioned, not addressed (\"$token\")")
        if (suffix !in vocative) return Verdict.Reject("name is part of a longer word (\"$token\")")

        // Running speech = the caller was already talking right before the name: at least RUNNING_SPEECH_SEC of
        // near (within FAR_DB of the name), reasonably confident speech in the second before it. A short "야"/"헤이" or
        // a stray token is not enough; far, quieter words (a TV) don't count.
        fun near(x: Word) = hit.level == 0.0 || x.level == 0.0 || x.level >= hit.level - FAR_DB
        val lead = inWindow.take(idx).filter { it.end > hit.start - 1.0 && it.conf >= 0.4 && near(it) && Text.norm(it.text) !in openers }
        val leadSec = lead.sumOf { (minOf(it.end, hit.start) - maxOf(it.start, hit.start - 1.0)).coerceAtLeast(0.0) }
        val before = inWindow.getOrNull(idx - 1)
        if (leadSec >= RUNNING_SPEECH_SEC && before != null && hit.start - before.end < RUNNING_SPEECH_GAP) {
            return Verdict.Reject("name inside running speech (after \"${lead.joinToString(" ") { it.text }}\")")
        }

        val after = inWindow.drop(idx + 1).filter { it.start <= hit.end + WINDOW_SEC }
        val nextTok = after.firstOrNull()?.let { Text.norm(it.text) }
        if (suffix.isEmpty() && nextTok != null && nextTok in mention && after.first().start - hit.end < 0.15) {
            // recogniser split "클로드 가" into two tokens
            return Verdict.Reject("name mentioned, not addressed (\"$token $nextTok\")")
        }
        val said = if (nextTok != null && nextTok in vocative && after.first().start - hit.end < 0.15) after.drop(1) else after
        return Verdict.Accept(said.joinToString(" ") { it.text }.trim())
    }
}
