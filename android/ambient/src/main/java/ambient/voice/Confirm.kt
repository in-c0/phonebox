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
/**
 * Keeps the spoken part of a loudness cut. Input: Silero VAD's speech probability per frame over the whole cut.
 * Before 0.2.10 a cut was judged as a whole (speech ≥ 15 % of its length), so Ji's sentence inside 4.6 s of room
 * noise (0.67 s of speech) was thrown away, and a noise-only cut that slipped through made Whisper write
 * "아이콘, 아이콘, …". Now Whisper only ever gets speech, with a little air around it.
 */
object SpeechSpans {
    const val THRESHOLD = 0.5f
    /** Total speech needed before anything is transcribed ("뭐야?" measured 0.4 s). */
    const val MIN_SPEECH_SEC = 0.25
    const val PAD_SEC = 0.25
    /** Pauses up to this long stay inside one span, so a sentence isn't chopped at a breath. */
    const val JOIN_SEC = 0.6

    /** Seconds of speech in the cut. */
    fun speechSec(probs: FloatArray, samples: Int, rate: Int = 16_000): Double =
        if (probs.isEmpty()) 0.0 else probs.count { it > THRESHOLD } * (samples.toDouble() / probs.size) / rate

    /** Sample ranges to keep, padded and joined; empty when there is too little speech. */
    fun spans(probs: FloatArray, samples: Int, rate: Int = 16_000): List<IntRange> {
        if (probs.isEmpty() || speechSec(probs, samples, rate) < MIN_SPEECH_SEC) return emptyList()
        val per = samples.toDouble() / probs.size
        val raw = ArrayList<IntArray>()
        var i = 0
        while (i < probs.size) {
            if (probs[i] > THRESHOLD) { var j = i; while (j + 1 < probs.size && probs[j + 1] > THRESHOLD) j++; raw += intArrayOf((i * per).toInt(), ((j + 1) * per).toInt()); i = j + 1 } else i++
        }
        val pad = (PAD_SEC * rate).toInt(); val join = (JOIN_SEC * rate).toInt()
        val out = ArrayList<IntArray>()
        for (r in raw) {
            val a = (r[0] - pad).coerceAtLeast(0); val b = (r[1] + pad).coerceAtMost(samples)
            if (out.isNotEmpty() && a - out.last()[1] <= join) out.last()[1] = maxOf(out.last()[1], b) else out += intArrayOf(a, b)
        }
        return out.map { it[0] until it[1] }
    }

    /** The cut with everything outside [spans] removed; null when there is too little speech to transcribe. */
    fun trim(pcm: ShortArray, probs: FloatArray, rate: Int = 16_000): ShortArray? {
        val keep = spans(probs, pcm.size, rate)
        if (keep.isEmpty()) return null
        val gap = ShortArray(rate / 5) // 0.2 s of silence where room noise was cut out between two spans
        var n = 0
        val parts = ArrayList<ShortArray>()
        keep.forEachIndexed { k, r -> if (k > 0) parts += gap; parts += pcm.copyOfRange(r.first, r.last + 1) }
        parts.forEach { n += it.size }
        val res = ShortArray(n); var o = 0
        parts.forEach { System.arraycopy(it, 0, res, o, it.size); o += it.size }
        return res
    }
}

object WhisperRun {
    const val THREADS = 4
    /**
     * Initial prompt for dictation; the phone and the journey replay both read it from here. Still the wake names, as
     * shipped. The replay (2026-12-03) shows it costs short sentences ("회의는 열두 시야" → "왜 이는 12시야?", or the
     * prompt echoed back and the line dropped), while an empty prompt lets 0.3 s of music through as words. Not changed
     * until one setting passes both cases in ambient-bench/journey.
     */
    const val DICTATION_PROMPT = TextVerifier.PROMPT
    /**
     * Floor 512 (≈10 s): at 256 Whisper looped on short commands ("메시지 잔송. 메시지 잔송.") and wrote the name
     * prompt into noise ("플레스, 클로드, 지피티, 메타."); 512–1024 were clean on the same clips (2026-12-03).
     */
    fun audioCtx(samples: Int): Int {
        val pos = (samples * 50L + 15_999) / 16_000 + 64
        return (((pos + 63) / 64) * 64).toInt().coerceIn(512, 1500)
    }
    /** Upper bound on decoded tokens: Korean speech stays well under 12 tokens/s; a loop hits the cap and stops. */
    fun maxTokens(samples: Int): Int = (samples * 12L / 16_000 + 24).toInt().coerceAtMost(224)

    private val names = "(?:자비스|재비스|클로드|지피티|쥐피티|메타)"
    private val promptLeak = Regex("$names(?:\\s*,\\s*$names){2,}[.,]?")
    private val bracketed = Regex("[\\[(（【♪][^\\])）】♪]*[\\])）】♪]")
    private val strayBracket = Regex("[\\[\\]()（）【】♪]")
    private val loop = Regex("(?:^|[\\s,.?!])([^\\s,.?!]+)(?:[\\s,.?!]+\\1){2,}(?=$|[\\s,.?!])")
    private val edgePunct = Regex("^[\\s.,?!·…]+|[\\s,·…]+$")

    /**
     * What Whisper writes when nobody is talking or when it loops (Ji's phone, 0.2.7): "[두근]", "(댄스)", the prompt
     * itself repeated, "알았어, 이제 그만. 알았어, 이제 그만.". Strips those so only spoken words remain.
     */
    fun clean(raw: String): String {
        if (promptLeak.containsMatchIn(raw)) return "" // the prompt echoed back: nothing in this window is trustworthy
        var t = raw.replace(bracketed, " ").replace(strayBracket, " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        if (loop.containsMatchIn(t)) return "" // one word 3+ times in a row: a decoder loop, not speech ("아이콘, 아이콘, …")
        t = collapseRepeats(t)
        return t.replace(edgePunct, "").trim()
    }

    /** "A. A. A" → "A"; "x, y, y, y" → "x, y". Compares words without punctuation. */
    fun collapseRepeats(t: String): String {
        val words = t.split(' ').filter { it.isNotEmpty() }
        if (words.size < 2) return t
        val key = words.map { it.trim('.', ',', '?', '!', '…').lowercase() }
        for (period in 1..words.size / 2) {
            var periodic = true
            for (i in period until key.size) if (key[i] != key[i % period]) { periodic = false; break }
            if (periodic) return words.take(period).joinToString(" ")
        }
        // a run of one word repeated 3+ times inside a longer line
        val out = ArrayList<String>()
        for (i in words.indices) {
            val n = out.size
            if (n >= 2 && key[i] == out[n - 1].trim('.', ',', '?', '!', '…').lowercase() &&
                key[i] == out[n - 2].trim('.', ',', '?', '!', '…').lowercase()) continue
            out += words[i]
        }
        return out.joinToString(" ")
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
