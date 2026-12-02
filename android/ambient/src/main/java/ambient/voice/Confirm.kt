package ambient.voice

/** Second-stage recogniser that only runs on a provisional wake (Whisper on the phone; whisper-cli in the benchmark). */
interface Confirmer {
    /** 16 kHz mono PCM around the name → transcript, or null if it couldn't run. */
    fun transcribe(pcm: ShortArray): String?
}

/**
 * How Whisper is run, shared by the phone (JNI) and the benchmark (whisper-cli) so both measure the same thing.
 * Whisper's encoder always works on a 30 s frame (1500 positions); our windows are 2–8 s, so most of that work is
 * on padding. [audioCtx] cuts the encoder to the clip (50 positions per second plus a margin) — the biggest
 * single speed-up. No temperature fallback: a failed decode is retried on the wider window instead.
 */
object WhisperRun {
    const val THREADS = 4
    fun audioCtx(samples: Int): Int {
        val pos = (samples * 50L + 15_999) / 16_000 + 64
        return (((pos + 63) / 64) * 64).toInt().coerceIn(256, 1500)
    }
}

/**
 * Decides address vs mention on an accurate transcript of the ~1.5 s before the name to 3 s after it. The cheap
 * spotter (Vosk grammar) only finds candidates; it can't hear particles ("클로드가") or write short names reliably.
 * Benchmark 2026-12-02: Whisper base writes "클로드가 그러는데", "오늘 클로드 써봤는데" verbatim.
 */
object TextVerifier {
    /** How the confirmer may spell each assistant (prompted with the names, so mostly exact). */
    val variants: Map<String, List<String>> = mapOf(
        "jarvis" to listOf("자비스", "재비스", "jarvis"),
        "claude" to listOf("클로드", "claude"),
        "gpt" to listOf("지피티", "쥐피티", "gpt", "지피"),
        "meta" to listOf("메타", "meta"),
    )
    /** Prompt that biases the confirmer toward writing the names correctly. */
    const val PROMPT = "자비스, 클로드, 지피티, 메타."
    const val NOT_HEARD = "confirmer did not hear the name"
    const val INSIDE = "name inside a sentence"

    private val vocative = setOf("", "야", "아", "씨", "님", "요", "라") // "자비스라" = how Whisper often writes "자비스야"
    private val mention = setOf("가", "는", "은", "를", "을", "의", "한테", "에게", "랑", "이랑", "하고", "도", "만", "처럼", "보다",
        "로", "으로", "이", "이가", "이는", "에서", "께", "s", "'s", "가요", "는요")
    private val openers = setOf("야", "헤이", "헤", "하이", "hey", "hi", "ok", "okay", "오케이", "저기", "음", "어", "아")

    /** Hangul syllables → jamo string, so "매타" is one edit from "메타" and "잡히스" two from "자비스". */
    fun jamo(s: String): String = buildString {
        for (c in s) {
            if (c in '\uAC00'..'\uD7A3') {
                val v = c - '\uAC00'
                append('\u1100' + v / 588); append('\u1161' + (v % 588) / 28)
                if (v % 28 != 0) append('\u11A7' + v % 28)
            } else append(c)
        }
    }

    fun edit(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) { val t = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t }
        }
        return d[b.length]
    }

    /** Length of the name-like prefix of [tok] (exact, or the closest within 2 jamo edits for Hangul names), or -1. */
    private fun nameLen(tok: String, names: List<String>): Int {
        names.filter { tok.startsWith(it) }.maxByOrNull { it.length }?.let { return it.length }
        var best = -1; var bestD = 3
        for (n in names.filter { it.first() in '\uAC00'..'\uD7A3' }) {
            for (k in n.length - 1..n.length + 1) {
                if (k < 2 || k > tok.length) continue
                val d = edit(jamo(tok.take(k)), jamo(n))
                if (d < bestD || (d == bestD && k > best)) { bestD = d; best = k }
            }
        }
        return if (bestD <= 2) best else -1
    }

    /** Hangul name within one jamo edit somewhere in [squashed] (spotter partials: "지피지" ≈ "지피티"). */
    fun fuzzyContains(squashed: String, name: String): Boolean {
        if (name.isEmpty() || name.first() !in '\uAC00'..'\uD7A3' || name.length < 3) return false
        val jn = jamo(name)
        for (i in 0..squashed.length - name.length) if (edit(jamo(squashed.substring(i, i + name.length)), jn) <= 1) return true
        return false
    }

    /** "헤이클로드", "배이클로드" (헤이 misheard): an opener glued to the name, exact or within 2 jamo edits. */
    private fun stripOpener(tok: String): String {
        openers.filter { it.length >= 2 && tok.startsWith(it) && tok.length > it.length }.maxByOrNull { it.length }?.let { return tok.removePrefix(it) }
        for (k in 1..2) {
            if (tok.length <= k + 1) continue
            val head = tok.take(k)
            if (openers.any { o -> o.length == k && o.first() in '\uAC00'..'\uD7A3' && edit(jamo(head), jamo(o)) <= 2 } &&
                variants.values.flatten().any { n -> tok.drop(k).startsWith(n) }) return tok.drop(k)
        }
        return tok
    }

    fun judge(text: String, profileId: String): Verdict {
        val names = (variants[profileId] ?: return Verdict.Reject("unknown profile")).map { it.lowercase() }
        // sentences, then words; punctuation inside a sentence is dropped
        val sentences = text.replace("\uFFFD", "").replace(Regex("(?<=\\b[A-Za-z])\\.(?=[A-Za-z]\\b)"), "").lowercase().split(Regex("[.?!。\\n]+")).map { s -> s.split(Regex("[\\s,，、~]+")).map { it.trim('"', '\'', '“', '”') }.filter { it.isNotEmpty() } }
        for (words in sentences) {
            val ws = words.map(::stripOpener)
            val i = ws.indexOfFirst { nameLen(it, names) > 0 }
            if (i < 0) continue
            val tok = ws[i]
            val suffix = tok.drop(nameLen(tok, names))
            if (suffix in mention) return Verdict.Reject("name mentioned, not addressed (\"$tok\")")
            if (suffix !in vocative) return Verdict.Reject("name is part of a longer word (\"$tok\")")
            val lead = words.take(i).filter { it !in openers }
            if (lead.isNotEmpty()) return Verdict.Reject("$INSIDE (after \"${lead.joinToString(" ")}\")")
            return Verdict.Accept(text.substringAfter(words[i], "").trim().trimStart(',', '.', '!', '?', ' ').trim())
        }
        return Verdict.Reject(NOT_HEARD)
    }
}
