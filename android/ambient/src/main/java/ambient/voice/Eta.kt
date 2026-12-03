package ambient.voice

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** Learns how long each route takes and says so first when it is slow ("예상 30초"). */
class Eta(seed: Map<String, List<Long>> = emptyMap()) {
    private val samples = HashMap<String, ArrayDeque<Long>>().apply { seed.forEach { (k, v) -> put(k, ArrayDeque(v.takeLast(KEEP))) } }

    fun record(route: String, ms: Long) {
        if (ms <= 0) return
        val q = samples.getOrPut(route) { ArrayDeque() }
        q.addLast(ms); while (q.size > KEEP) q.removeFirst()
    }

    fun expectedMs(route: String): Long {
        val q = samples[route]
        if (q.isNullOrEmpty()) return DEFAULTS[route] ?: 0
        val s = q.sorted(); return s[s.size / 2]
    }

    /** Seconds to announce, rounded to a friendly number, or null when the route is quick. */
    fun announceSec(route: String): Int? {
        val ms = expectedMs(route)
        if (ms < ANNOUNCE_OVER_MS) return null
        val s = ms / 1000.0
        return when {
            s < 10 -> s.roundToInt()
            s < 60 -> ((s / 5).roundToInt() * 5)
            else -> ((s / 30).roundToInt() * 30)
        }
    }

    fun snapshot(): Map<String, List<Long>> = samples.mapValues { it.value.toList() }

    companion object {
        const val KEEP = 20
        const val ANNOUNCE_OVER_MS = 4000L
        val DEFAULTS = mapOf("brain:CLAUDE_MAC" to 12_000L, "brain:GPT_MAC" to 20_000L, "weather" to 1_500L)
    }
}

/** Scripted lines; the small reflex layer never improvises. */
object Phrases {
    private fun en(v: Voice) = v.lang.startsWith("en")
    fun wakeAck(p: Profile) = if (en(p.voice)) (if (p.id == "jarvis") "Yes, Ji?" else "Yes?") else (if (p.id == "jarvis") "네, Ji?" else "네?")
    fun likeThis(v: Voice) = if (en(v)) "Like this?" else "이렇게요?"
    fun languageSet(v: Voice) = if (en(v)) "Right away, Ji." else "알겠어요, Ji."
    fun saved(v: Voice) = if (en(v)) "Got it." else "저장했어요."
    fun reverted(v: Voice) = if (en(v)) "Back to how it was." else "원래대로 돌렸어요."
    fun cancelled(v: Voice) = if (en(v)) "Cancelled." else "취소했어요."
    fun sent(v: Voice) = if (en(v)) "Sending." else "보낼게요."
    fun eta(v: Voice, s: Int) = if (en(v)) "About $s seconds." else "예상 ${s}초."
    fun switched(p: Profile) = if (en(p.voice)) "${p.display} here." else "${p.display}예요."
    fun switchedWithHistory(p: Profile) = if (en(p.voice)) "${p.display} here. Your next send includes recent chat."
        else "${p.display}예요. 다음 메시지를 전송하면 최근 대화도 함께 보내요."
    fun noted(v: Voice, brainUp: Boolean) = if (en(v)) (if (brainUp) "Noted. Say the send word to send it." else "Noted. The Mac isn't connected yet, so I can't answer.")
        else (if (brainUp) "적었어요. 보내려면 메시지 전송이라고 해주세요." else "적었어요. 맥이 아직 연결 안 돼서 대답은 못 해요.")
    fun nothingToSend(v: Voice) = if (en(v)) "There's nothing to send yet." else "보낼 내용이 아직 없어요."
    fun brainOffline(v: Voice) = if (en(v)) "I can't reach the Mac. I kept your draft." else "맥에 연결이 안 돼요. 초안은 남겨뒀어요."
    fun notWired(p: Profile) = if (en(p.voice)) "${p.display}'s brain isn't connected yet." else "${p.display} 두뇌는 아직 연결 안 됐어요."
    fun rejected(v: Voice) = if (en(v)) "It was refused. Your draft is back." else "전송이 거절됐어요. 초안은 돌려놨어요."
    fun uncertain(v: Voice) = if (en(v)) "I'm not sure it went through. Checking." else "전송됐는지 확실하지 않아요. 확인해볼게요."
    fun stillUnknown(v: Voice) = if (en(v)) "Still unknown, so I won't resend." else "아직 확인이 안 돼서 다시 보내진 않을게요."
    fun busy(v: Voice) = if (en(v)) "Still waiting on the last answer." else "아직 이전 답을 기다리는 중이에요."
    fun time(v: Voice, h: Int, m: Int): String =
        if (en(v)) "It's %d:%02d.".format(if (h % 12 == 0) 12 else h % 12, m) + if (h < 12) " a.m." else " p.m."
        else "${if (h < 12) "오전" else "오후"} ${if (h % 12 == 0) 12 else h % 12}시 ${m}분이에요."
    fun weather(v: Voice, w: WeatherReport): String = if (en(v))
        "${if (w.dayOffset == 0) "Today" else "Tomorrow"} in ${w.place}: ${w.minC} to ${w.maxC} degrees, ${w.rainPct}% chance of rain."
    else "${if (w.dayOffset == 0) "오늘" else "내일"} ${w.place} ${w.minC}도에서 ${w.maxC}도, 비 올 확률 ${w.rainPct}%예요."
    fun weatherFailed(v: Voice) = if (en(v)) "I couldn't get the weather." else "날씨를 못 가져왔어요."
}

data class WeatherReport(val dayOffset: Int, val place: String, val minC: Int, val maxC: Int, val rainPct: Int)

enum class Earcon { WAKE, SLEEP, THINK, SENT, NOTED }

/** Earcons are synthesised, not files: short, soft, distinct in pitch direction. 16-bit mono PCM. */
object EarconSynth {
    const val RATE = 22_050

    fun pcm(e: Earcon): ShortArray = when (e) {
        Earcon.WAKE -> notes(listOf(660.0 to 0.07, 990.0 to 0.10))           // rising: awake
        Earcon.SLEEP -> notes(listOf(880.0 to 0.07, 520.0 to 0.12))          // falling: asleep
        Earcon.SENT -> notes(listOf(784.0 to 0.05, 1175.0 to 0.05, 1568.0 to 0.07))
        Earcon.NOTED -> notes(listOf(1320.0 to 0.04), peak = 0.10)                // a soft tick: "got that line"
        Earcon.THINK -> notes(listOf(440.0 to 0.18, 0.0 to 0.55), peak = 0.12) // one soft pulse; caller loops it
    }

    private fun notes(seq: List<Pair<Double, Double>>, peak: Double = 0.22): ShortArray {
        val out = ArrayList<Short>()
        for ((f, dur) in seq) {
            val n = (RATE * dur).toInt()
            for (i in 0 until n) {
                val env = minOf(1.0, i / (RATE * 0.008), (n - i) / (RATE * 0.03)) // click-free attack/release
                val v = if (f == 0.0) 0.0 else sin(2 * PI * f * i / RATE) * env * peak
                out += (v * Short.MAX_VALUE).toInt().toShort()
            }
        }
        return out.toShortArray()
    }
}
