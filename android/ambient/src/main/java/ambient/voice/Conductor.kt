package ambient.voice

import ambient.Conversation
import ambient.Reconciled
import ambient.SessionBook

enum class Phase { SLEEPING, VERIFYING, LISTENING, CONFIRMING, THINKING }

enum class Availability { UP, OFFLINE, NOT_WIRED }

/** Side effects for the Android layer to perform. The conductor itself never touches audio or network. */
sealed class Fx {
    data class Play(val earcon: Earcon) : Fx()
    data class Say(val text: String, val voice: Voice) : Fx()
    data class ThinkLoop(val on: Boolean) : Fx()
    data class Listen(val on: Boolean) : Fx()
    /** Throw away buffered wake audio: rejected wakes are never stored or sent. */
    object DiscardWakeAudio : Fx()
    data class Ask(val profile: Profile, val submissionId: String, val text: String, val conversation: Conversation, val handoff: String = "") : Fx()
    data class Reconcile(val profile: Profile, val submissionId: String) : Fx()
    data class FetchWeather(val dayOffset: Int) : Fx()
    data class SaveProfile(val profile: Profile) : Fx()
    data class Log(val line: String) : Fx()
}

/**
 * The reflex layer's state machine: provisional wake → verify → listen → (settings / local answers /
 * dictation) → explicit send → think → speak. Delivery safety lives in [SessionBook]; this class only
 * decides *what* to do next and returns it as [Fx].
 *
 * Stage-1 limits, stated, not hidden: no speaker verification (every utterance counts as the owner's,
 * so `trustedSpeaker = true`), echo is detected only as "our TTS was playing".
 */
class Conductor(
    profiles: List<Profile>,
    private val book: SessionBook,
    private val eta: Eta,
    private val clock: () -> Long,
    private val hourMinute: () -> Pair<Int, Int>,
    private val brain: (Brain) -> Availability,
) {
    var profiles: List<Profile> = profiles; private set
    var phase = Phase.SLEEPING; private set
    var current: Profile? = null; private set

    private var wakeAt = 0L
    private var lastActivity = 0L
    private var confirmFrom: Voice? = null
    private var awaiting: Pair<String, Long>? = null // submission id → ask start
    private var weatherAt = 0L
    private val heldWhileThinking = ArrayList<String>()
    private val completed = ArrayDeque<Pair<String, String>>()
    private var recentHistoryTarget: String? = null
    private var hinted = false // the send-word hint is spoken once per wake

    fun draft(): String? = current?.let { book.draft(it.id) }
    fun etaSnapshot(): Eta = eta

    // ---- events -------------------------------------------------------------------------------

    fun wake(profileId: String): List<Fx> {
        val p = profiles.firstOrNull { it.id == profileId } ?: return listOf(Fx.Log("unknown profile $profileId"))
        if (phase == Phase.THINKING) return listOf(Fx.Log("wake ignored while thinking"))
        if (phase == Phase.VERIFYING) return emptyList()
        if (phase != Phase.SLEEPING && current?.id == p.id) return emptyList() // already listening to it
        current = p; phase = Phase.VERIFYING; wakeAt = clock(); lastActivity = wakeAt
        return listOf(Fx.Play(Earcon.WAKE), Fx.Log("provisional wake: ${p.display}"))
    }

    /** Woken by the confirmer alone (loudness onset, no spotter hit): sound and accept in one step. */
    fun wakeConfirmed(v: Verdict.Accept): List<Fx> {
        val id = v.profileId ?: return emptyList()
        if (phase != Phase.SLEEPING) return emptyList()
        return wake(id) + verified(v)
    }

    fun verified(v: Verdict): List<Fx> {
        if (phase != Phase.VERIFYING) return emptyList()
        val p = current!!
        return when (v) {
            is Verdict.Reject -> toSleep(Fx.DiscardWakeAudio, Fx.Log("false wake → sleep: ${v.reason}"))
            is Verdict.Accept -> {
                val called = v.profileId?.let { id -> profiles.firstOrNull { it.id == id } }
                if (called != null && called.id != p.id) current = called
                val p = current!!
                if (!book.wake(p.id, verified = true, resume = false)) return toSleep(Fx.Log("session store unavailable"))
                clearHandoff()
                phase = Phase.LISTENING; lastActivity = clock(); hinted = false
                val fx = mutableListOf<Fx>(Fx.Listen(true), Fx.Log("awake: ${p.display}"))
                if (v.seed.isBlank()) fx += Fx.Say(Phrases.wakeAck(p), p.voice) else fx += utterance(v.seed)
                fx
            }
        }
    }

    /** A final STT result. [echo] = captured while our own TTS was audible: ignored entirely. */
    fun utterance(text: String, echo: Boolean = false): List<Fx> {
        val p = current ?: return emptyList()
        if (echo) return listOf(Fx.Log("ignored own voice (${text.length} chars)"))
        if (phase !in setOf(Phase.LISTENING, Phase.CONFIRMING, Phase.THINKING)) return emptyList()
        lastActivity = clock()
        val cmd = Commands.parse(text, confirming = phase == Phase.CONFIRMING)
        val fx = mutableListOf<Fx>()

        if (phase == Phase.CONFIRMING) {
            when (cmd) {
                Cmd.Confirm -> return keepVoice(p, say = true)
                Cmd.Revert -> {
                    val back = p.copy(voice = confirmFrom ?: p.voice)
                    replace(back); confirmFrom = null; phase = Phase.LISTENING
                    return listOf(Fx.Say(Phrases.reverted(back.voice), back.voice))
                }
                is Cmd.Setting -> Unit
                else -> fx += keepVoice(p, say = false) // moving on = keep it
            }
        }
        val me = current!!
        when (cmd) {
            is Cmd.Send -> fx += send(me, cmd.tail)
            Cmd.Cancel -> fx += if (phase == Phase.THINKING) listOf(Fx.Say(Phrases.busy(me.voice), me.voice)) else {
                book.cancel(me.id); listOf(Fx.Say(Phrases.cancelled(me.voice), me.voice)) + toSleep(Fx.Log("cancelled, draft discarded"))
            }
            Cmd.Sleep -> fx += toSleep(Fx.Log("asleep, draft kept"))
            is Cmd.Setting -> fx += setting(me, cmd.change)
            Cmd.Time -> { val (h, m) = hourMinute(); fx += Fx.Say(Phrases.time(me.voice, h, m), me.voice) }
            is Cmd.Weather -> { weatherAt = clock(); fx += Fx.FetchWeather(cmd.dayOffset) }
            is Cmd.Dictate -> if (cmd.text.isNotBlank()) {
                if (phase == Phase.THINKING) heldWhileThinking += cmd.text
                else if (!book.append(me.id, cmd.text)) fx += Fx.Log("draft append refused")
                else if (!hinted) { hinted = true; fx += Fx.Say(Phrases.noted(me.voice, brain(me.brain) == Availability.UP), me.voice) }
                else fx += Fx.Play(Earcon.NOTED) // every line gets a sign of life
            }
            is Cmd.Switch -> fx += switchTo(me, cmd.toId)
            Cmd.Confirm, Cmd.Revert -> Unit
        }
        return fx
    }

    fun spoken(): List<Fx> { lastActivity = clock(); return emptyList() }

    fun weather(report: WeatherReport?): List<Fx> {
        val p = current ?: return emptyList()
        if (weatherAt > 0) eta.record("weather", clock() - weatherAt)
        weatherAt = 0; lastActivity = clock()
        return listOf(Fx.Say(report?.let { Phrases.weather(p.voice, it) } ?: Phrases.weatherFailed(p.voice), p.voice))
    }

    fun brainReceived(id: String): List<Fx> {
        val p = ownerOf(id) ?: return emptyList()
        book.received(p.id, id); return listOf(Fx.Log("bridge received $id"))
    }

    fun brainReply(id: String, text: String, conversationId: String?): List<Fx> {
        val p = ownerOf(id) ?: return listOf(Fx.Log("reply for unknown submission $id"))
        val submission = book.pending(p.id) ?: return emptyList()
        if (!book.accepted(p.id, id, conversationId)) return listOf(Fx.Log("reply not accepted by book ($id)"))
        val activeAsk = awaiting?.takeIf { it.first == id }
        if (activeAsk == null) return if (phase == Phase.SLEEPING) listOf(Fx.Say(text, p.voice)) else emptyList()
        eta.record("brain:${p.brain}", clock() - activeAsk.second)
        if (phase == Phase.THINKING && current?.id == p.id) {
            completed.addLast(submission.text.take(MAX_USER_CHARS) to text.take(MAX_ASSISTANT_CHARS))
            while (completed.size > MAX_EXCHANGES) completed.removeFirst()
            if (submission.handoff.isNotEmpty()) recentHistoryTarget = null
        }
        return afterAnswer(p, listOf(Fx.ThinkLoop(false), Fx.Say(text, p.voice)))
    }

    /** [definitive] = the bridge refused it for sure; otherwise the outcome is unknown and is never resent. */
    fun brainFailed(id: String, definitive: Boolean, reason: String): List<Fx> {
        val p = ownerOf(id) ?: return emptyList()
        val fx = mutableListOf<Fx>(Fx.ThinkLoop(false), Fx.Log("send failed ($reason), definitive=$definitive"))
        if (definitive) { book.rejected(p.id, id); fx += Fx.Say(Phrases.rejected(p.voice), p.voice) }
        else { fx += Fx.Say(Phrases.uncertain(p.voice), p.voice); fx += Fx.Reconcile(p, id) }
        awaiting = null
        if (phase == Phase.THINKING) phase = Phase.LISTENING
        lastActivity = clock()
        return fx
    }

    fun reconciled(id: String, outcome: Reconciled, text: String?, conversationId: String?): List<Fx> {
        val p = profiles.firstOrNull { book.pending(it.id)?.id == id } ?: return emptyList()
        return when (outcome) {
            Reconciled.ACCEPTED -> {
                book.reconcile(p.id, id, outcome, conversationId)
                afterAnswer(p, listOfNotNull(text?.let { Fx.Say(it, p.voice) }))
            }
            Reconciled.NOT_FOUND -> {
                book.reconcile(p.id, id, outcome)
                listOf(Fx.Say(if (p.voice.lang.startsWith("en")) "It never arrived. Say the send word to send it again."
                    else "안 보내졌어요. 다시 보내려면 메시지 전송이라고 말해 주세요.", p.voice))
            }
            Reconciled.UNKNOWN -> listOf(Fx.Say(Phrases.stillUnknown(p.voice), p.voice))
        }
    }

    fun tick(): List<Fx> {
        val now = clock()
        return when (phase) {
            Phase.VERIFYING -> if (now - wakeAt > VERIFY_TIMEOUT_MS) toSleep(Fx.DiscardWakeAudio, Fx.Log("verification timed out")) else emptyList()
            Phase.CONFIRMING -> if (now - lastActivity > CONFIRM_TIMEOUT_MS) keepVoice(current!!, say = false) else emptyList()
            Phase.LISTENING -> if (now - lastActivity > IDLE_SLEEP_MS) toSleep(Fx.Log("30 s of silence → asleep, draft kept")) else emptyList()
            else -> emptyList()
        }
    }

    // ---- internals ----------------------------------------------------------------------------

    private fun send(p: Profile, tail: String): List<Fx> {
        if (phase == Phase.THINKING) return listOf(Fx.Say(Phrases.busy(p.voice), p.voice))
        val pending = book.pending(p.id)
        if (pending != null && pending.state != ambient.Delivery.AUTHORIZED) return listOf(Fx.Say(Phrases.stillUnknown(p.voice), p.voice))
        if (tail.isNotBlank()) book.append(p.id, tail)
        when (brain(p.brain)) {
            Availability.NOT_WIRED -> return listOf(Fx.Say(Phrases.notWired(p), p.voice))
            Availability.OFFLINE -> return listOf(Fx.Say(Phrases.brainOffline(p.voice), p.voice))
            Availability.UP -> Unit
        }
        val history = if (recentHistoryTarget == p.id) renderHistory() else ""
        val sub = book.authorize(p.id, explicit = true, trustedSpeaker = true, echo = false, handoff = history)
            ?: return listOf(Fx.Say(Phrases.nothingToSend(p.voice), p.voice))
        val inFlight = book.beginDispatch(p.id, sub.id) ?: return listOf(Fx.Log("dispatch refused for ${sub.id}"))
        phase = Phase.THINKING; awaiting = inFlight.id to clock()
        val fx = mutableListOf<Fx>(Fx.Play(Earcon.SENT))
        val secs = eta.announceSec("brain:${p.brain}")
        fx += Fx.Say(if (secs != null) Phrases.sent(p.voice) + " " + Phrases.eta(p.voice, secs) else Phrases.sent(p.voice), p.voice)
        fx += Fx.ThinkLoop(true)
        fx += Fx.Ask(p, inFlight.id, inFlight.text, inFlight.conversation, inFlight.handoff)
        return fx
    }

    private fun switchTo(from: Profile, toId: String?): List<Fx> {
        if (phase == Phase.THINKING) return listOf(Fx.Say(Phrases.busy(from.voice), from.voice))
        val order = profiles.map { it.id }
        val next = toId?.let { id -> profiles.firstOrNull { it.id == id } }
            ?: profiles[(order.indexOf(from.id) + 1) % profiles.size]
        if (next.id == from.id) return listOf(Fx.Say(Phrases.switched(next), next.voice))
        book.sleep()
        current = next; hinted = false
        if (!book.wake(next.id, verified = true, resume = false)) return listOf(Fx.Log("session store unavailable"))
        if (phase == Phase.CONFIRMING) phase = Phase.LISTENING
        // Only existing, wired bridge profiles can share bridge-bound history. Never generalize
        // this to a future phone-local brain without a separate local-to-remote privacy policy.
        recentHistoryTarget = next.id.takeIf { completed.isNotEmpty() && from.brain in BRIDGE_BRAINS &&
            next.brain in BRIDGE_BRAINS && brain(next.brain) == Availability.UP && book.pending(next.id) == null }
        val ack = if (recentHistoryTarget == next.id) Phrases.switchedWithHistory(next) else Phrases.switched(next)
        return listOf(Fx.Play(Earcon.WAKE), Fx.Say(ack, next.voice), Fx.Log("switched ${from.id} → ${next.id}"))
    }

    private fun clearHandoff() {
        completed.clear()
        recentHistoryTarget = null
    }

    private fun renderHistory(): String {
        fun quote(s: String) = buildString {
            append(34.toChar())
            for (ch in s) when (ch.code) {
                34, 92 -> { append(92.toChar()); append(ch) }
                10, 13 -> { append(92.toChar()); append(if (ch.code == 10) 'n' else 'r') }
                else -> append(ch)
            }
            append(34.toChar())
        }
        val selected = ArrayDeque<String>()
        var length = 0
        for ((user, assistant) in completed.reversed()) {
            val pair = "User: " + quote(user) + "\nAssistant: " + quote(assistant)
            if (length + pair.length + 1 > SessionBook.MAX_HANDOFF) break
            selected.addFirst(pair)
            length += pair.length + 1
        }
        return selected.joinToString("\n")
    }

    private fun setting(p: Profile, c: SettingChange): List<Fx> {
        val v = p.voice
        val next = when (c) {
            SettingChange.PitchUp -> v.copy(pitch = v.pitch + 0.12f)
            SettingChange.PitchDown -> v.copy(pitch = v.pitch - 0.12f)
            SettingChange.Faster -> v.copy(rate = v.rate + 0.15f)
            SettingChange.Slower -> v.copy(rate = v.rate - 0.15f)
            SettingChange.NextVoice -> v.copy(voiceIndex = v.voiceIndex + 1)
            is SettingChange.Language -> v.copy(lang = c.lang, voiceIndex = -1)
        }.clamp()
        val updated = p.copy(voice = next)
        replace(updated)
        if (c is SettingChange.Language) { // owner's example: "Speak in English" → "Right away, Ji." — no confirm loop
            if (phase == Phase.CONFIRMING) phase = Phase.LISTENING
            confirmFrom = null
            return listOf(Fx.Say(Phrases.languageSet(next), next), Fx.SaveProfile(updated))
        }
        if (phase != Phase.CONFIRMING) { confirmFrom = v; if (phase != Phase.THINKING) phase = Phase.CONFIRMING }
        return listOf(Fx.Say(Phrases.likeThis(next), next))
    }

    private fun keepVoice(p: Profile, say: Boolean): List<Fx> {
        confirmFrom = null; phase = Phase.LISTENING; lastActivity = clock()
        return listOfNotNull(Fx.SaveProfile(p), if (say) Fx.Say(Phrases.saved(p.voice), p.voice) else null)
    }

    private fun afterAnswer(p: Profile, fx: List<Fx>): List<Fx> {
        awaiting = null; lastActivity = clock()
        val out = fx.toMutableList()
        if (phase == Phase.THINKING && current?.id == p.id) {
            phase = Phase.LISTENING
            book.wake(p.id, verified = true, resume = true) // same wake = same conversation
            heldWhileThinking.forEach { book.append(p.id, it) }; heldWhileThinking.clear()
        }
        return out
    }

    private fun ownerOf(id: String): Profile? = profiles.firstOrNull { book.pending(it.id)?.id == id }

    private fun replace(p: Profile) {
        profiles = profiles.map { if (it.id == p.id) p else it }
        if (current?.id == p.id) current = p
    }

    private fun toSleep(vararg extra: Fx): List<Fx> {
        val wasAwake = phase != Phase.SLEEPING
        book.sleep(); phase = Phase.SLEEPING // an in-flight answer is still spoken when it lands
        clearHandoff()
        heldWhileThinking.clear()
        confirmFrom = null
        return (if (wasAwake) listOf(Fx.Play(Earcon.SLEEP), Fx.Listen(false)) else emptyList()) + extra
    }

    companion object {
        private val BRIDGE_BRAINS = setOf(Brain.CLAUDE_MAC, Brain.GPT_MAC)
        private const val MAX_EXCHANGES = 3
        private const val MAX_USER_CHARS = 600
        private const val MAX_ASSISTANT_CHARS = 300
        const val VERIFY_TIMEOUT_MS = 9_000L // 3 s window + on-device confirmer (~2–4 s on an S10-class phone)
        const val CONFIRM_TIMEOUT_MS = 6_000L
        const val IDLE_SLEEP_MS = 30_000L
    }
}
