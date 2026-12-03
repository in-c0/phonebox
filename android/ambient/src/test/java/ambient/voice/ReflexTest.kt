package ambient.voice

import ambient.Conversation
import ambient.Delivery
import ambient.Reconciled
import ambient.SessionBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeVerifierTest {
    private val names = listOf("자비스", "jarvis", "클로드", "claude", "메타", "meta")
    private fun win(vararg w: Word, hit: Pair<Double, Double>, self: Boolean = false) =
        WakeWindow("x", hit.first, hit.second, w.toList(), selfSpeaking = self)

    @Test fun nameAloneIsAnAddress() {
        val v = WakeVerifier.judge(win(Word("자비스", 3.0, 3.5), hit = 3.0 to 3.5), names)
        assertEquals(Verdict.Accept(""), v)
    }

    @Test fun nameThenRequestSeedsTheDraft() {
        val v = WakeVerifier.judge(win(Word("클로드", 1.0, 1.4), Word("내일", 1.8, 2.1), Word("비", 2.2, 2.3), Word("와", 2.35, 2.5), hit = 1.0 to 1.4), names)
        assertEquals(Verdict.Accept("내일 비 와"), v)
    }

    @Test fun vocativeAndOpenerAccepted() {
        assertTrue(WakeVerifier.judge(win(Word("자비스야", 1.0, 1.6), hit = 1.0 to 1.4), names) is Verdict.Accept)
        assertTrue(WakeVerifier.judge(win(Word("hey", 0.7, 0.9), Word("jarvis", 0.95, 1.4), hit = 0.95 to 1.4), names) is Verdict.Accept)
    }

    @Test fun ownVoiceRejected() {
        assertTrue(WakeVerifier.judge(win(Word("자비스", 1.0, 1.4), hit = 1.0 to 1.4, self = true), names) is Verdict.Reject)
    }

    @Test fun longerWordRejected() {
        val v = WakeVerifier.judge(win(Word("메타버스", 1.0, 1.8), hit = 1.0 to 1.4), names)
        assertTrue(v.toString(), v is Verdict.Reject)
    }

    @Test fun mentionRejected() {
        assertTrue(WakeVerifier.judge(win(Word("클로드가", 1.0, 1.6), Word("그러는데", 1.7, 2.2), hit = 1.0 to 1.4), names) is Verdict.Reject)
        assertTrue(WakeVerifier.judge(win(Word("클로드", 1.0, 1.4), Word("가", 1.45, 1.55), hit = 1.0 to 1.4), names) is Verdict.Reject)
    }

    @Test fun runningSpeechRejected() {
        val v = WakeVerifier.judge(win(Word("나", 0.1, 0.3), Word("오늘", 0.4, 0.8), Word("클로드", 0.9, 1.3), Word("써봤는데", 1.35, 1.9), hit = 0.9 to 1.3), names)
        assertTrue(v.toString(), v is Verdict.Reject)
    }

    @Test fun pauseBeforeNameIsFine() {
        val v = WakeVerifier.judge(win(Word("음악", 0.0, 0.4), Word("클로드", 1.2, 1.6), hit = 1.2 to 1.6), names)
        assertTrue(v is Verdict.Accept)
    }

    @Test fun spelledOutNameIsGluedBack() {
        val v = WakeVerifier.judge(win(Word("지", 1.0, 1.15), Word("피", 1.18, 1.3), Word("티", 1.32, 1.5), Word("안녕", 1.9, 2.3), hit = 1.0 to 1.5), listOf("지피티"))
        assertEquals(Verdict.Accept("안녕"), v)
        assertTrue(WakeVerifier.partialHit("어 지 피 티", Profiles.DEFAULTS)?.id == "gpt")
        assertNull(WakeVerifier.partialHit("오늘 피자 먹자", Profiles.DEFAULTS))
    }

    @Test fun morphemeSplitNamesAndStrayTokensStillWake() {
        // what the small Korean model actually emits: names split into morphemes, a breath read as "어"
        assertEquals(Verdict.Accept("몇 시야"), WakeVerifier.judge(win(Word("자비", 1.0, 1.25), Word("스", 1.25, 1.4), Word("몇", 1.6, 1.8), Word("시야", 1.8, 2.1), hit = 1.0 to 1.4), names))
        assertTrue(WakeVerifier.judge(win(Word("자", 1.0, 1.1), Word("비스", 1.1, 1.4), Word("야", 1.4, 1.5), hit = 1.0 to 1.4), names) is Verdict.Accept)
        assertTrue(WakeVerifier.judge(win(Word("어", 0.6, 0.85, conf = 0.4), Word("자비스", 0.9, 1.4, conf = 0.5), hit = 0.9 to 1.4), names) is Verdict.Accept)
        // a split mention is still a mention
        assertTrue(WakeVerifier.judge(win(Word("클로", 1.0, 1.2), Word("드", 1.2, 1.4), Word("가", 1.4, 1.5), hit = 1.0 to 1.4), names) is Verdict.Reject)
    }

    @Test fun unheardOrLowConfidenceRejected() {
        assertTrue(WakeVerifier.judge(win(Word("크로", 1.0, 1.4), hit = 1.0 to 1.4), names) is Verdict.Reject)
        assertTrue(WakeVerifier.judge(win(Word("클로드", 1.0, 1.4, conf = 0.2), hit = 1.0 to 1.4), names) is Verdict.Reject)
    }
}

class CommandsTest {
    @Test fun sendWordMustEndTheUtterance() {
        assertEquals(Cmd.Send(""), Commands.parse("메시지 전송"))
        assertEquals(Cmd.Send("이거 정리해줘"), Commands.parse("이거 정리해줘 메시지 전송"))
        assertEquals(Cmd.Send(""), Commands.parse("Trigger send."))
        // quoted / talked about: not a send
        assertTrue(Commands.parse("메시지 전송이라고 하면 보내져") is Cmd.Dictate)
        assertTrue(Commands.parse("메시지 전송 기능 만들어줘") is Cmd.Dictate)
    }

    @Test fun settingsAreImmediateReflexes() {
        assertEquals(Cmd.Setting(SettingChange.Language("en")), Commands.parse("Speak in English"))
        assertEquals(Cmd.Setting(SettingChange.NextVoice), Commands.parse("목소리 바꿔"))
        assertEquals(Cmd.Setting(SettingChange.PitchDown), Commands.parse("좀 더 낮게"))
        assertEquals(Cmd.Setting(SettingChange.Slower), Commands.parse("천천히 말해"))
    }

    @Test fun confirmOnlyWhileConfirming() {
        assertEquals(Cmd.Confirm, Commands.parse("좋아", confirming = true))
        assertTrue(Commands.parse("좋아") is Cmd.Dictate)
        assertEquals(Cmd.Revert, Commands.parse("원래대로", confirming = true))
    }

    @Test fun localQuestions() {
        assertEquals(Cmd.Time, Commands.parse("지금 몇 시야"))
        for (q in listOf("몇 시야?", "지금 몇시예요?", "What time is it?", "지금 시간 알려줘."))
            assertEquals(q, Cmd.Time, Commands.parse(q))
        // a question about something said earlier goes to the brain, not the clock
        assertTrue(Commands.parse("그래서 몇 시였지?") is Cmd.Dictate)
        assertEquals(Cmd.Weather(1), Commands.parse("내일 비 와?"))
        assertEquals(Cmd.Weather(0), Commands.parse("오늘 날씨 어때"))
        assertTrue(Commands.parse("몇 시에 회의 잡으면 좋을지 일정 보고 정리해줘") is Cmd.Dictate)
    }

    @Test fun cancelAndSleep() {
        assertEquals(Cmd.Cancel, Commands.parse("취소"))
        assertEquals(Cmd.Sleep, Commands.parse("잘 자"))
        assertTrue(Commands.parse("그만두고 싶은 이유를 정리해줘") is Cmd.Dictate)
    }
}

class EtaTest {
    @Test fun announcesOnlySlowRoutes() {
        val e = Eta()
        assertEquals(10, e.announceSec("brain:CLAUDE_MAC"))
        assertNull(e.announceSec("weather"))
        repeat(5) { e.record("brain:CLAUDE_MAC", 28_000) }
        assertEquals(30, e.announceSec("brain:CLAUDE_MAC"))
        repeat(20) { e.record("brain:CLAUDE_MAC", 2_000) }
        assertNull(e.announceSec("brain:CLAUDE_MAC"))
    }

    @Test fun earconsAreDistinctAndClickFree() {
        val wake = EarconSynth.pcm(Earcon.WAKE); val sleep = EarconSynth.pcm(Earcon.SLEEP)
        assertTrue(wake.isNotEmpty() && sleep.isNotEmpty())
        assertTrue(kotlin.math.abs(wake.first().toInt()) < 200 && kotlin.math.abs(wake.last().toInt()) < 200)
    }
}

class ConductorTest {
    private var now = 0L
    private var avail = Availability.UP
    private val book = SessionBook()
    private val c = Conductor(Profiles.DEFAULTS, book, Eta(), { now }, { 14 to 5 }, { avail })

    private fun awake(id: String = "jarvis", seed: String = ""): List<Fx> { c.wake(id); return c.verified(Verdict.Accept(seed)) }
    private inline fun <reified T : Fx> List<Fx>.one(): T = filterIsInstance<T>().single()

    @Test fun provisionalWakePlaysSoundThenFalseWakeSleeps() {
        val fx = c.wake("claude")
        assertEquals(Earcon.WAKE, fx.one<Fx.Play>().earcon)
        val back = c.verified(Verdict.Reject("tv"))
        assertTrue(Fx.DiscardWakeAudio in back)
        assertEquals(Earcon.SLEEP, back.one<Fx.Play>().earcon)
        assertEquals(Phase.SLEEPING, c.phase)
        assertNull(book.active())
    }

    @Test fun nameAloneGetsSpokenAckInItsOwnVoice() {
        val fx = awake("jarvis")
        val say = fx.one<Fx.Say>()
        assertEquals("네, Ji?", say.text)
        assertEquals(Profiles.DEFAULTS.first { it.id == "jarvis" }.voice, say.voice)
        assertEquals(Phase.LISTENING, c.phase)
    }

    @Test fun nothingLeavesWithoutTheSendWord() {
        awake("claude")
        assertTrue(c.utterance("이 코드 왜 안 돌아가는지 봐줘").none { it is Fx.Ask })
        now += 25_000
        assertTrue(c.tick().none { it is Fx.Ask })
        val fx = c.utterance("메시지 전송")
        val ask = fx.one<Fx.Ask>()
        assertEquals("이 코드 왜 안 돌아가는지 봐줘", ask.text)
        assertEquals(Conversation.New, ask.conversation)
        assertEquals(Delivery.IN_FLIGHT, book.pending("claude")!!.state)
        assertTrue(fx.any { it is Fx.ThinkLoop && it.on })
        assertTrue("slow brain announces ETA first", fx.one<Fx.Say>().text.contains("예상"))
    }

    @Test fun echoNeverSends() {
        awake("claude", seed = "안녕")
        assertTrue(c.utterance("메시지 전송", echo = true).none { it is Fx.Ask })
        assertEquals(null, book.pending("claude"))
    }

    @Test fun replyIsSpokenAndSameWakeContinuesTheConversation() {
        awake("claude", seed = "첫 질문")
        val id = c.utterance("메시지 전송").one<Fx.Ask>().submissionId
        c.brainReceived(id)
        val fx = c.brainReply(id, "답이에요", "conv-1")
        assertEquals("답이에요", fx.one<Fx.Say>().text)
        assertEquals(Phase.LISTENING, c.phase)
        c.utterance("두 번째")
        assertEquals(Conversation.Resume("conv-1"), c.utterance("메시지 전송").one<Fx.Ask>().conversation)
    }

    @Test fun newWakeStartsANewConversation() {
        awake("claude", seed = "q")
        val id = c.utterance("메시지 전송").one<Fx.Ask>().submissionId
        c.brainReply(id, "a", "conv-1")
        c.utterance("잘 자")
        awake("claude", seed = "다른 얘기")
        assertEquals(Conversation.New, c.utterance("메시지 전송").one<Fx.Ask>().conversation)
    }

    @Test fun voiceChangeAsksLikeThisThenSavesOnYes() {
        awake("jarvis")
        val fx = c.utterance("목소리 좀 낮게")
        val say = fx.one<Fx.Say>()
        assertEquals("이렇게요?", say.text)
        assertTrue(say.voice.pitch < 0.85f)
        assertEquals(Phase.CONFIRMING, c.phase)
        val more = c.utterance("좀 더 낮게").one<Fx.Say>()
        assertTrue(more.voice.pitch < say.voice.pitch)
        val ok = c.utterance("좋아")
        assertTrue(ok.any { it is Fx.SaveProfile })
        assertEquals(Phase.LISTENING, c.phase)
    }

    @Test fun revertRestoresTheVoiceBeforeTheWholeRound() {
        awake("jarvis")
        val before = c.current!!.voice
        c.utterance("빠르게"); c.utterance("더 빠르게")
        val back = c.utterance("원래대로").one<Fx.Say>()
        assertEquals(before, back.voice)
        assertEquals(before, c.current!!.voice)
    }

    @Test fun speakInEnglishIsImmediate() {
        awake("jarvis")
        val fx = c.utterance("Speak in English")
        assertEquals("Right away, Ji.", fx.one<Fx.Say>().text)
        assertTrue(fx.any { it is Fx.SaveProfile })
        assertEquals("en", c.current!!.voice.lang)
    }

    @Test fun timeAndWeatherAreLocalAndNeedNoSendWord() {
        awake("gpt")
        assertEquals("오후 2시 5분이에요.", c.utterance("몇 시야").one<Fx.Say>().text)
        assertEquals(1, c.utterance("내일 비 와?").one<Fx.FetchWeather>().dayOffset)
        assertTrue(c.weather(WeatherReport(1, "시드니", 15, 22, 60)).one<Fx.Say>().text.contains("60%"))
        assertEquals(null, book.pending("gpt"))
    }

    @Test fun cancelDiscardsAndSleepsButSilenceKeepsDraft() {
        awake("claude", seed = "초안")
        now += 31_000
        assertEquals(Earcon.SLEEP, c.tick().one<Fx.Play>().earcon)
        awake("claude")
        assertEquals("초안", book.draft("claude"))
        c.utterance("취소")
        assertEquals("", book.draft("claude"))
        assertEquals(Phase.SLEEPING, c.phase)
    }

    @Test fun offlineOrUnwiredBrainFailsOutLoudAndKeepsDraft() {
        awake("meta", seed = "hello")
        avail = Availability.NOT_WIRED
        assertEquals("메타 두뇌는 아직 연결 안 됐어요.", c.utterance("메시지 전송").one<Fx.Say>().text)
        avail = Availability.OFFLINE
        assertTrue(c.utterance("메시지 전송").one<Fx.Say>().text.contains("맥"))
        assertEquals("hello", book.draft("meta"))
        assertNull(book.pending("meta"))
    }

    @Test fun uncertainFailureReconcilesInsteadOfResending() {
        awake("claude", seed = "q")
        val id = c.utterance("메시지 전송").one<Fx.Ask>().submissionId
        val fx = c.brainFailed(id, definitive = false, reason = "timeout")
        assertNotNull(fx.filterIsInstance<Fx.Reconcile>().singleOrNull())
        assertTrue("uncertain: no resend possible", c.utterance("메시지 전송").none { it is Fx.Ask })
        c.reconciled(id, Reconciled.NOT_FOUND, null, null)
        assertEquals(Delivery.AUTHORIZED, book.pending("claude")!!.state)
        assertEquals(id, c.utterance("메시지 전송").one<Fx.Ask>().submissionId) // same id → bridge dedupes
    }

    @Test fun definitiveRefusalReturnsDraft() {
        awake("claude", seed = "q")
        val id = c.utterance("메시지 전송").one<Fx.Ask>().submissionId
        c.brainFailed(id, definitive = true, reason = "400")
        assertNull(book.pending("claude"))
        assertEquals("q", book.draft("claude"))
    }

    @Test fun confirmerCanCorrectWhoWasCalled() {
        c.wake("claude")
        c.verified(Verdict.Accept("오늘 날씨", "gpt"))
        assertEquals("gpt", c.current!!.id)
        assertEquals("gpt", book.active())
    }

    @Test fun switchModelOnRequest() {
        awake("claude")
        assertEquals(Cmd.Switch(null), Commands.parse("다른 모델로 바꿔줘"))
        assertEquals(Cmd.Switch("gpt"), Commands.parse("지피티로 바꿔줘"))
        val fx = c.utterance("다른 모델로 바꿔줘")
        assertEquals("지피티예요.", fx.one<Fx.Say>().text)
        assertEquals("gpt", c.current!!.id); assertEquals("gpt", book.active())
        assertEquals("jarvis", c.utterance("자비스로 바꿔").let { c.current!!.id })
        assertEquals(Cmd.Switch("gpt"), Commands.parse("지피트로 바꿔줘")) // how Whisper writes it in a male voice
    }

    /** Verbatim from Ji's phone, 0.2.7 (2026-12-03). */
    @Test fun whisperNoiseAndLoopsAreCleaned() {
        assertEquals("", WhisperRun.clean("[두근]"))
        assertEquals("", WhisperRun.clean("(댄스)"))
        assertEquals("", WhisperRun.clean("[댄스, 클로드, 지피티, 메타. [댄스, 클로드, 지피티, 메타. [댄스, 클로드, 지피"))
        assertEquals("", WhisperRun.clean("아비스, 지피티, 지피티, 지피티, 지피티, 지피티, 지피티, 지피"))
        assertEquals("", WhisperRun.clean("플레스, 클로드, 지피티, 메타."))
        assertEquals("알았어, 이제 그만.", WhisperRun.clean("알았어, 이제 그만. 알았어, 이제 그만."))
        assertEquals("메시지 전송", WhisperRun.clean("메시지 전송 메시지 전송"))
        assertEquals("회의 11시에서 12시로 바뀌었어. 예약은 하지마.", WhisperRun.clean("회의 11시에서 12시로 바뀌었어. 예약은 하지마."))
        assertEquals("뭐야?", WhisperRun.clean("뭐야?"))
        assertEquals("클로드한테 물어봐", WhisperRun.clean("클로드한테 물어봐"))
        assertEquals(Cmd.Sleep, Commands.parse("알았어, 이제 그만."))
        assertTrue(WhisperRun.audioCtx(16_000) >= 512)
        // 0.2.8 on Ji's phone: music → word loops
        assertEquals("", WhisperRun.clean("아이콘, 아이콘, 아이콘, 아이콘, 아이콘, 아이콘, 아이?"))
        assertEquals("", WhisperRun.clean("이, 이, 이, 이, 이, 이,"))
        assertEquals("", WhisperRun.clean("클로드, 기업, 기업, 기업, 기업, 기업."))
        assertEquals("뭐야, 왜 이래?", WhisperRun.clean("뭐야, 왜 이래?"))
        assertEquals("응 응 알았어", WhisperRun.clean("응 응 알았어"))
    }

    @Test fun explicitSwitchCarriesCompletedCorrectionsButNotTheOldDraft() {
        awake("claude", seed = "회의는 11시야. 아니, 12시로 바뀌었어. 아직 예약하지 마.")
        val first = c.utterance("메시지 전송").one<Fx.Ask>()
        c.brainReply(first.submissionId, "12시로 기억할게.", "claude-session")
        c.utterance("아직 안 보낸 비공개 초안")
        val switched = c.utterance("지피티로 바꿔줘")
        assertTrue(switched.none { it is Fx.Ask })
        assertTrue(switched.one<Fx.Say>().text.contains("최근 대화"))
        c.utterance("그래서 몇 시였지?")
        val next = c.utterance("메시지 전송").one<Fx.Ask>()
        assertEquals(Brain.GPT_MAC, next.profile.brain)
        assertEquals(Conversation.New, next.conversation)
        assertEquals("그래서 몇 시였지?", next.text)
        assertTrue(next.handoff.contains("12시로 바뀌었어. 아직 예약하지 마."))
        assertFalse(next.handoff.contains("비공개 초안"))
        assertEquals("아직 안 보낸 비공개 초안", book.draft("claude"))
        c.brainReply(next.submissionId, "12시예요.", "gpt-session")
        c.utterance("고마워")
        val follow = c.utterance("메시지 전송").one<Fx.Ask>()
        assertEquals(Conversation.Resume("gpt-session"), follow.conversation)
        assertTrue(follow.handoff.isEmpty())
    }

    @Test fun newWakeDoesNotForwardThePreviousWake() {
        awake("claude", seed = "previous session")
        val ask = c.utterance("메시지 전송").one<Fx.Ask>()
        c.brainReply(ask.submissionId, "private answer", "old-session")
        now += Conductor.IDLE_SLEEP_MS + 1
        c.tick()
        awake("claude")
        c.utterance("지피티로 바꿔줘")
        c.utterance("new question")
        assertTrue(c.utterance("메시지 전송").one<Fx.Ask>().handoff.isEmpty())
    }

    @Test fun verifiedRetryKeepsTheSameHandoffAndSubmissionId() {
        awake("claude", seed = "first question")
        val first = c.utterance("메시지 전송").one<Fx.Ask>()
        c.brainReply(first.submissionId, "first answer", "first-id")
        c.utterance("지피티로 바꿔줘")
        c.utterance("follow-up")
        val ask = c.utterance("메시지 전송").one<Fx.Ask>()
        c.brainFailed(ask.submissionId, definitive = false, reason = "timeout")
        assertTrue(c.utterance("메시지 전송").none { it is Fx.Ask })
        c.reconciled(ask.submissionId, Reconciled.NOT_FOUND, null, null)
        assertEquals(ask, c.utterance("메시지 전송").one<Fx.Ask>())
    }

    @Test fun handoffPromptKeepsTheFullCurrentMessageWithinBridgeLimit() {
        val history = "User: old\nAssistant: old answer\nUser: new\nAssistant: new answer"
        val current = "x".repeat(19_774) + "중요"
        val prompt = HandoffPrompt.compose(current, history)
        assertTrue(prompt.length <= 20_000)
        assertTrue(prompt.endsWith(current))
        assertEquals("y".repeat(20_000), HandoffPrompt.compose("y".repeat(20_000), history))
    }

    @Test fun dictationAlwaysGetsASignOfLife() {
        awake("claude")
        avail = Availability.OFFLINE
        assertTrue(c.utterance("오늘 회의 정리해줘").one<Fx.Say>().text.contains("맥"))
        assertEquals(Earcon.NOTED, c.utterance("그리고 메일도").one<Fx.Play>().earcon)
    }

    @Test fun verificationTimeoutSleeps() {
        c.wake("jarvis"); now += 10_000
        assertTrue(Fx.DiscardWakeAudio in c.tick())
    }
}

class TextVerifierTest {
    private fun ok(t: String, p: String) = TextVerifier.judge(t, p) is Verdict.Accept
    @Test fun addressesAndMentions() {
        assertEquals(Verdict.Accept("몇 시야."), TextVerifier.judge("자비스, 몇 시야.", "jarvis"))
        assertTrue(ok("하이클로드", "claude")); assertTrue(ok("야 자비스", "jarvis"))
        assertTrue(ok("G.P.T.", "gpt")); assertTrue(ok("배이클로드", "claude"))
        assertTrue(ok("매타.", "meta")); assertTrue(ok("잡히스야.", "jarvis")); assertTrue(ok("지필", "gpt"))
        assertFalse(ok("클로드가 그러는데 이거 괜찮대.", "claude"))
        assertFalse(ok("오늘 클로드 써봤는데 진짜 좋더라", "claude"))
        assertFalse(ok("메타버스 관련 뉴스 봤어?", "meta"))
        assertFalse(ok("지피티한테 물어봤더니 모르더라.", "gpt"))
        assertFalse(ok("오늘 날씨가 좋네요.", "meta"))
    }
}

class TestTapeTest {
    private fun frame(v: Int) = ShortArray(1600) { v.toShort() }

    @Test fun offMeansNothingIsKept() {
        val tapes = ArrayList<TestTape.Tape>(); val t = TestTape({ false }) { tapes += it }
        repeat(1000) { t.feed(frame(5), 1600, awake = false, nowMs = 0) }; t.wake(0); t.close()
        assertTrue(tapes.isEmpty())
    }

    @Test fun firstNinetySecondsThenAWakeWithPreRollUntilAsleep() {
        val tapes = ArrayList<TestTape.Tape>(); val t = TestTape({ true }) { tapes += it }
        repeat(900) { t.feed(frame(1), 1600, awake = false, nowMs = 1_000) }          // 90 s after start
        assertEquals(listOf("start"), tapes.map { it.reason }); assertEquals(90 * 16000, tapes[0].pcm.size)
        repeat(200) { t.feed(frame(2), 1600, awake = false, nowMs = 2_000) }          // 20 s asleep: nothing kept
        assertEquals(1, tapes.size)
        t.wake(100_000)
        repeat(100) { t.feed(frame(3), 1600, awake = true, nowMs = 3_000) }           // 10 s awake
        repeat(30) { t.feed(frame(4), 1600, awake = false, nowMs = 4_000) }           // asleep again: 3 s tail
        assertEquals(2, tapes.size); assertEquals("wake", tapes[1].reason)
        assertEquals((8 + 10 + 3) * 16000, tapes[1].pcm.size)                         // 8 s before the name is on the tape
        assertEquals(2.toShort(), tapes[1].pcm[0]); assertEquals(92_000L, tapes[1].startedAtMs)
    }

    @Test fun aStartTapeThatIsAwakeRunsOnAndEveryTapeIsCapped() {
        val tapes = ArrayList<TestTape.Tape>(); val t = TestTape({ true }) { tapes += it }
        repeat(100) { t.feed(frame(1), 1600, awake = false, nowMs = 0) }; t.wake(0)
        repeat(3000) { t.feed(frame(1), 1600, awake = true, nowMs = 0) }              // stays awake for 5 min
        assertEquals("start+wake", tapes[0].reason); assertEquals(180 * 16000, tapes[0].pcm.size)
    }
}

class CaptureRecoveryTest {
    @Test fun deadRecorderReopensImmediately() {
        assertTrue(CaptureRecovery().shouldReopen(-6, deadObject = true))
    }

    @Test fun transientErrorsDoNotReopenButPersistentErrorsDo() {
        val r = CaptureRecovery()
        repeat(9) { assertFalse(r.shouldReopen(-3, false)) }
        assertFalse(r.shouldReopen(1600, false))
        repeat(9) { assertFalse(r.shouldReopen(-3, false)) }
        assertTrue(r.shouldReopen(-3, false))
    }

    @Test fun retriesBackOffAndAHealthyReadResetsTheDelay() {
        val r = CaptureRecovery()
        assertEquals(listOf(250L, 500L, 1000L, 1000L), List(4) { r.retryDelayMs() })
        assertTrue(r.hadFailure)
        r.receivedSound()
        assertFalse(r.hadFailure)
        assertEquals(250L, r.retryDelayMs())
    }
}

class MicWatchTest {
    private fun frame(amp: Int) = ShortArray(1600) { if (it % 2 == 0) amp.toShort() else (-amp).toShort() }

    @Test fun reportsLevelsThreeTimesThenStaysQuiet() {
        val notes = ArrayList<String>(); val w = MicWatch({ notes += it })
        repeat(1200) { w.feed(frame(300), 1600, false) }
        assertEquals(3, notes.size)
        assertTrue(notes[0], notes[0].startsWith("mic 10s: rms -41 peak -41 dB") && notes[0].contains("silenced=false"))
    }

    @Test fun saysWhenAnotherAppHoldsTheMicAndWhenItIsBack() {
        // a voice call in another app: the system keeps our capture open and hands us silence
        val notes = ArrayList<String>(); val deaf = ArrayList<MicWatch.Reason?>(); val w = MicWatch({ notes += it }, { deaf += it })
        repeat(20) { w.feed(frame(300), 1600, false) }
        repeat(50) { w.feed(frame(0), 1600, true) }
        repeat(20) { w.feed(frame(300), 1600, false) }
        assertEquals(listOf(MicWatch.Reason.SILENCED_BY_SYSTEM, null), deaf)
        assertTrue(notes.any { it.contains("3 s of exact zeros") } && notes.any { it == "mic: back" })
    }

    @Test fun failedReadsAreDeafButAQuietRoomIsNot() {
        val deaf = ArrayList<MicWatch.Reason?>(); val w = MicWatch({}, { deaf += it })
        repeat(100) { w.feed(frame(0), 1600, null) }   // exact zeros alone: noted, never shown as "another app"
        assertTrue(deaf.isEmpty())
        repeat(10) { w.feed(frame(0), -3, null) }
        assertEquals(listOf<MicWatch.Reason?>(MicWatch.Reason.READ_FAILED), deaf)
    }
}

class SpeechSpansTest {
    /** 32 ms frames, speech between the given seconds. */
    private fun probs(sec: Double, vararg speech: Pair<Double, Double>) =
        FloatArray((sec / 0.032).toInt()) { i -> val t = i * 0.032; if (speech.any { t >= it.first && t < it.second }) 0.9f else 0.02f }
    private fun pcm(sec: Double) = ShortArray((16000 * sec).toInt()) { (it % 100).toShort() }

    @Test fun keepsASentenceInsideRoomNoise() {
        // Ji's phone, 0.2.9: "skipped (no speech: 0.67s of 4.6s)" — her sentence, thrown away by the whole-cut ratio
        val out = SpeechSpans.trim(pcm(4.6), probs(4.6, 2.0 to 2.67))
        assertNotNull(out)
        assertTrue(out!!.size / 16000.0 in 1.0..1.3) // 0.67 s + 0.25 s air on each side
    }

    @Test fun noiseOnlyCutIsSkipped() {
        assertNull(SpeechSpans.trim(pcm(5.5), probs(5.5)))
        assertNull(SpeechSpans.trim(pcm(3.0), probs(3.0, 1.0 to 1.1))) // a 0.1 s blip is not speech
        assertNull(SpeechSpans.trim(pcm(3.0), FloatArray(0)))
    }

    @Test fun breathStaysInsideLongNoiseIsCut() {
        assertEquals(1, SpeechSpans.spans(probs(4.0, 0.5 to 1.5, 1.9 to 3.0), 64000).size)   // 0.4 s pause: one span
        val two = SpeechSpans.spans(probs(8.0, 0.5 to 1.5, 5.0 to 6.0), 128000)
        assertEquals(2, two.size)                                                           // 3.5 s of room noise removed
        assertTrue(SpeechSpans.trim(pcm(8.0), probs(8.0, 0.5 to 1.5, 5.0 to 6.0))!!.size / 16000.0 in 3.0..3.4)
        assertEquals(1.0, SpeechSpans.speechSec(probs(8.0, 0.5 to 1.5), 128000), 0.05)
    }
}

class SegmenterTest {
    private fun tone(sec: Double, amp: Double) = ShortArray((16000 * sec).toInt()) { i -> (Math.sin(i * 0.2) * amp * 32767).toInt().toShort() }
    private fun feedAll(s: Segmenter, a: ShortArray) { var i = 0; while (i < a.size) { val n = minOf(1600, a.size - i); s.feed(a.copyOfRange(i, i + n), n); i += n } }

    @Test fun cutsOneUtteranceBetweenPauses() {
        val out = ArrayList<ShortArray>()
        val s = Segmenter(selfSpeaking = { false }) { out += it }
        feedAll(s, tone(1.0, 0.005)); feedAll(s, tone(1.2, 0.3)); feedAll(s, tone(1.5, 0.005))
        assertEquals(1, out.size)
        assertTrue(out[0].size / 16000.0 in 1.2..2.5)
    }

    @Test fun steadyRoomNoiseAfterGatedSilenceIsNotEndlessSpeech() {
        // Ji's phone, 0.2.8: a noise suppressor gates a quiet room to almost nothing, the room estimate followed it down,
        // and ordinary room noise then ran cut after cut to MAX_SEC ("whisper …/15.0s"). With a floor and an estimate
        // that keeps moving inside a cut, the noise becomes the room once and a sentence after it is cut on its own.
        val out = ArrayList<ShortArray>()
        val s = Segmenter(selfSpeaking = { false }) { out += it }
        feedAll(s, tone(2.0, 0.00002)); feedAll(s, tone(40.0, 0.006))
        assertTrue("noise cuts: ${out.map { it.size / 16000.0 }}", out.size <= 1 && out.all { it.size / 16000.0 < 11.0 })
        val before = out.size
        feedAll(s, tone(1.2, 0.3)); feedAll(s, tone(1.5, 0.006))
        assertEquals(before + 1, out.size)
        assertTrue(out.last().size / 16000.0 in 1.2..2.6)
    }

    @Test fun saysWhyACutWasDropped() {
        var speaking = false; val why = ArrayList<String>()
        val s = Segmenter(selfSpeaking = { speaking }, onDrop = { why += it }) { }
        feedAll(s, tone(1.0, 0.005)); feedAll(s, tone(0.5, 0.3)); speaking = true; feedAll(s, tone(0.5, 0.3)); speaking = false; feedAll(s, tone(1.5, 0.005))
        assertEquals(1, why.size) // our own voice started inside the cut: dropped, and the diagnostics say so
    }

    @Test fun dropsWhatWasHeardWhileSpeaking() {
        var speaking = false
        val out = ArrayList<ShortArray>()
        val s = Segmenter(selfSpeaking = { speaking }) { out += it }
        feedAll(s, tone(1.0, 0.005)); speaking = true; feedAll(s, tone(1.0, 0.3)); speaking = false; feedAll(s, tone(1.5, 0.005))
        assertEquals(0, out.size)
    }
}
