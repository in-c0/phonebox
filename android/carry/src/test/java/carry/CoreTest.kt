package carry

import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private val apps = listOf(App("YouTube", "com.google.android.youtube"), App("YouTube Music", "com.google.android.apps.youtube.music"), App("Settings", "com.android.settings"),
        App("Gallery", "com.sec.android.gallery3d"), App("KakaoTalk", "com.kakao.talk"), App("Chrome", "com.android.chrome"), App("설정 도우미", "x.y"))
    private fun p(s: String) = Reflex.parse(s, apps)

    @Test fun opensApps() {
        for (s in listOf("Open YouTube.", "launch youtube", "유튜브 열어줘", "유튜브 켜 줘", "유튜브를 열어주세요")) assertEquals(s, Act.Open(apps[0]), p(s))
        assertEquals(Act.Open(apps[2]), p("설정 열어줘")); assertEquals(Act.Open(apps[3]), p("open photos")); assertEquals(Act.Open(apps[4]), p("카톡 열어줘"))
        assertEquals("not installed: said at once", Act.NoApp("netflix"), p("open Netflix")); assertEquals(Act.NoApp("넷플릭스"), p("넷플릭스 열어줘"))
        val cams = apps + App("Camera", "com.other.cam") + App("Camera", "com.sec.android.app.camera", true) + App("Camera Assistant", "com.samsung.cameraassistant", true)
        for (s in listOf("Open camera.", "Open the camera", "open camara", "카메라 열어줘", "카메라 켜줘")) assertEquals(s, "com.sec.android.app.camera", (Reflex.parse(s, cams) as? Act.Open)?.app?.pkg)
        assertEquals("only a longer name", "com.samsung.cameraassistant", (Reflex.parse("open camera", apps + cams.last()) as? Act.Open)?.app?.pkg)
    }
    @Test fun navigates() {
        assertEquals(Act.Global("home"), p("Go home.")); assertEquals(Act.Global("back"), p("뒤로 가줘")); assertEquals(Act.Scroll("down"), p("scroll down"))
        assertEquals(Act.Scroll("down"), p("아래로 내려줘")); assertEquals(Act.Scroll("up"), p("위로")); assertEquals(Act.Stop, p("멈춰!")); assertEquals(Act.Stop, p("Stop."))
    }
    @Test fun tapsAndTypes() {
        assertEquals(Act.Tap("search"), p("tap the search button")); assertEquals(Act.Tap("검색"), p("검색 눌러줘")); assertEquals(Act.Tap("검색"), p("검색 버튼을 눌러 줘"))
        assertEquals(Act.Type("milk and eggs, bread"), p("type milk and eggs, bread")); assertEquals(Act.Type("우유"), p("우유라고 입력해줘"))
    }
    @Test fun leavesTheRestToTheModel() {
        for (s in listOf("open YouTube and search for cats", "유튜브 열고 고양이 검색해줘", "what's the cheapest ramen on this menu?", "이 메뉴에서 제일 싼 라면 뭐야", "turn on Wi-Fi", "")) assertNull(s, p(s))
    }
    @Test fun neverPaysSendsOrDeletes() {
        for (l in listOf("Pay now", "Buy", "Send", "Delete", "보내기", "결제하기", "삭제", "A\$4.99", "12,000원", "Place order")) assertNotNull(l, Guard.tap(l, "com.shop"))
        for (l in listOf("Search", "Wi-Fi", "Display", "Payload docs", "Sender name", "다음", "Postcode", "")) assertNull(l, Guard.tap(l, "com.shop"))
        assertNotNull(Guard.app("com.commbank.netbank")); assertNotNull(Guard.tap("Balance", "com.samsung.android.spay")); assertNull(Guard.app("com.android.settings"))
        assertNotNull(Guard.enter("com.kakao.talk")); assertNull(Guard.enter("com.android.chrome")); assertNotNull(Guard.type(true, "com.android.chrome"))
    }
    @Test fun readsModelReplies() {
        val a = Action.parse("<summary>Tap Wi-Fi.</summary>\n<tool_call>{\"action_type\":\"click\",\"coordinate\":[880,146]}</tool_call>")!!
        assertEquals("click", a.kind); assertEquals(880, a.x); assertEquals("Tap Wi-Fi.", a.summary)
        assertEquals("25", Action.parse("<tool_call>{\"action_type\":\"answer\",\"text\":\"25\"}</tool_call>")!!.text)
        for (bad in listOf("", "<tool_call>{}</tool_call>", "<tool_call>{\"action_type\":\"click\"}</tool_call>", "<tool_call>{\"action_type\":\"click\",\"coordinate\":[2000,5]}</tool_call>",
            "<tool_call>{\"action_type\":\"shell\",\"text\":\"rm\"}</tool_call>", "<tool_call>{\"action_type\":\"click\",\"coor")) assertNull(bad, Action.parse(bad))
    }
    private fun c(pct: Int = 80, charging: Boolean = false, save: Boolean = false, heat: Int = 0, low: Boolean = false, busy: Boolean = false, since: Long = 600_000, choice: Choice = Choice.AUTO) =
        Policy.plan(Conditions(pct, charging, save, heat, low, busy, since, choice))
    @Test fun staysLoadedWhenIdle() {
        val idle = c(); assertEquals(Mode.IDLE, idle.mode); assertTrue(idle.keepModel && idle.keepSpeech)
        assertEquals(Mode.ACTIVE, c(since = 5_000).mode); assertEquals(Mode.ACTIVE, c(busy = true).mode)
    }
    @Test fun givesMemoryBack() {
        assertFalse(c(pct = 15).keepModel); assertTrue("charging", c(pct = 15, charging = true).keepModel); assertFalse(c(save = true).keepModel); assertFalse(c(choice = Choice.SAVER).keepModel)
        assertFalse(c(low = true).keepModel); assertTrue("not mid-command", c(low = true, busy = true).keepModel); assertTrue("loads on demand in saver", c(pct = 15).mayThink)
    }
    @Test fun heatStopsThinking() {
        assertTrue(c(heat = 2).threads < c().threads); assertFalse(c(heat = 3).mayThink); assertTrue(c(heat = 3).keepModel); assertFalse(c(heat = 4).keepModel); assertFalse(c(heat = 4, busy = true).mayThink)
    }
    @Test fun hearsThroughRepeats() {
        for (s in listOf(" 뒤로 가줘. 뒤로 가줘. 뒤로 가줘. 뒤로", "뒤로 가줘.", "뒤로 가 주세요", "뒤로 가줄래?")) assertEquals(s, Act.Global("back"), p(Reflex.clean(s)))
        assertEquals(Act.Scroll("down"), p(Reflex.clean("Scroll down. Scroll down. Scr"))); assertEquals(Act.Scroll("down"), p("아래로 내려주세요")); assertEquals(Act.Open(apps[0]), p("유튜브 열어주세요"))
        assertEquals("Go back. Open YouTube.", Reflex.clean("[BLANK_AUDIO] Go back. Open YouTube.")); assertEquals("", Reflex.clean("[BLANK_AUDIO]"))
    }
    @Test fun wakeUpHoldsTheModelForAMinute() {
        fun s(since: Long, woken: Boolean, low: Boolean = false) = Policy.plan(Conditions(15, false, false, 0, low, false, since, Choice.AUTO, woken)).keepModel
        assertTrue(s(5_000, true)); assertFalse(s(61_000, true)); assertFalse(s(5_000, false)); assertFalse("memory wins", s(5_000, true, low = true))
    }
    /** Frames until listening ends, or null when it never does. Levels in dB, one per 20 ms. */
    private fun ends(vararg parts: Pair<Int, Double>): Int? { val g = Endpoint(30); var n = 0; val r = kotlin.random.Random(3)
        for ((len, db) in parts) repeat(len) { n++; if (g.feed(if (db < -90) db else db + r.nextDouble(-3.0, 3.0))) return n }; return null }
    @Test fun stopsListeningAfterSpeech() {
        for (room in listOf(-70.0, -55.0, -48.0, -40.0)) for (start in listOf(0, 1, 10)) {       // phones often deliver pure zeros first
            val end = ends(start to -100.0, 40 to room, 60 to -24.0, 300 to room); assertNotNull("room $room, $start silent frames: never ends", end)
            assertTrue("room $room, $start: $end", end!! - (start + 100) in 25..45)
            assertNull("room $room, $start: nobody spoke", ends(start to -100.0, 400 to room))
        }
        assertNotNull("a pause inside a sentence is kept", ends(40 to -55.0, 30 to -24.0, 20 to -55.0, 30 to -24.0, 100 to -55.0).also { assertTrue(it!! > 120) })
    }
    @Test fun picksTheNewestCarryBuild() {
        fun pick(vararg tags: String) = Update.newest(tags.joinToString("") { "<entry><id>tag:github.com,2008:Repository/1477279830/$it</id><title>carry-v99</title></entry>" }, 5)
        assertEquals(12L, pick("carry-v6", "carry-v12", "v0.99.0", "carry-v9")); assertNull("same or older", pick("carry-v5", "carry-v4")); assertNull(pick())
        val sha = "a".repeat(64); fun about(code: Int = 7, hash: String = sha, file: String = "carry-1.0.apk") = Update.about("""{"code":$code,"name":"Carry 1.0","file":"$file","sha256":"$hash"}""", 7)
        assertEquals(Release(7, "Carry 1.0", "https://github.com/in-c0/phonebox/releases/download/carry-v7/carry-1.0.apk", sha), about())
        for (bad in listOf({ about(code = 8) }, { about(hash = "") }, { about(file = "../../x/carry.apk") })) assertTrue(runCatching { bad() }.isFailure)
    }
    @Test fun readsWhileTheOwnerTalks() {
        val asked = ArrayList<String>(); val reader = Reader()
        val w = object : Whisper { override fun lang(pcm: FloatArray): String { asked += "lang"; return "en" }; override fun text(pcm: FloatArray, lang: String): String { asked += "text ${pcm.size}"; return if (pcm.size < 20) "Open Settings." else "Open Settings and turn on Wi-Fi." } }
        val apps = listOf(App("Settings", "s")); fun session(l: String) = reader.Session(w, l) { Reflex.whole(it, apps) }
        val a = session("auto"); a.voice(FloatArray(5)); a.pause(FloatArray(10), 100L); assertEquals("Open Settings.", a.text(FloatArray(12), 100L)); assertTrue(a.enough(100L))
        assertEquals("language once, text once", listOf("lang", "text 10"), asked)
        asked.clear(); val b = session("en"); b.pause(FloatArray(10), 100L); reader.queue { }.get(); assertTrue(b.enough(100L)); assertFalse("more was said", b.enough(200L))
        assertEquals("Open Settings and turn on Wi-Fi.", b.text(FloatArray(30), 200L)); assertFalse(b.enough(200L)); assertFalse("lang" in asked)
        // captions: drafts show words, never end listening, and give way to a reading that counts
        val said = ArrayList<String>(); val drops = ArrayList<Boolean>(); val gate = java.util.concurrent.CountDownLatch(1)
        val slow = object : Whisper { override fun lang(pcm: FloatArray) = "en"; override fun drop(on: Boolean) { drops += on; if (on) gate.countDown() }; override fun text(pcm: FloatArray, lang: String): String { if (pcm.size == 7) gate.await(); return "Words ${pcm.size}" } }
        val c = reader.Session(slow, "en", { said += it }) { true }; c.draft(35) { FloatArray(5) }; reader.queue { }.get(); assertEquals(listOf("Words 5"), said); assertFalse(c.enough(0L))
        c.draft(50) { error("too soon to copy the sound again") }
        c.draft(65) { FloatArray(7) }; c.pause(FloatArray(9), 300L); assertEquals("Words 9", c.text(FloatArray(9), 300L)); assertEquals("the dropped draft is not shown", listOf("Words 5", "Words 9"), said); assertFalse("the reading that counts is not dropped", drops.last())
        reader.Session(slow, "en") { true }.draft(35) { error("no captions, no drafts") }
        // after Stop nothing of the old command shows
        said.clear(); val inside = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1)
        val late = object : Whisper { override fun lang(pcm: FloatArray) = "en"; override fun text(pcm: FloatArray, lang: String): String { inside.countDown(); go.await(); return "Old words" } }
        val old = reader.Session(late, "en", { said += it }) { true }; old.pause(FloatArray(9), 1L); inside.await(); old.cancel(); go.countDown(); reader.queue { }.get(); assertTrue(said.isEmpty())
        // a language that could not be told is asked again, never guessed for the whole command
        val used = ArrayList<String>(); var first = true
        val unsure = object : Whisper { override fun lang(pcm: FloatArray) = if (first) { first = false; "" } else "ko"; override fun text(pcm: FloatArray, lang: String): String { used += lang; return "설정 열어줘." } }
        val k = reader.Session(unsure, "auto", { }) { true }; k.voice(FloatArray(5)); k.draft(35) { error("language unknown") }; k.pause(FloatArray(9), 5L); k.text(FloatArray(9), 5L); assertEquals(listOf("ko"), used)
        // a word and a pause do not settle the language of the whole command
        used.clear(); val guess = object : Whisper { override fun lang(pcm: FloatArray) = if (pcm.size < 8) "en" else "ko"; override fun text(pcm: FloatArray, lang: String): String { used += lang; return "설정 열어줘." } }
        val g = reader.Session(guess, "auto") { false }; g.pause(FloatArray(5), 1L, sure = false); reader.queue { }.get(); g.voice(FloatArray(8)); assertEquals("설정 열어줘.", g.text(FloatArray(9), 2L)); assertEquals(listOf("en", "ko"), used)
        // Stop while the words are being recognised ends the wait with nothing
        val on = java.util.concurrent.CountDownLatch(1); val halt = java.util.concurrent.CountDownLatch(1)
        val long = object : Whisper { override fun lang(pcm: FloatArray) = "en"; override fun drop(on: Boolean) { if (on && begun) halt.countDown() }; @Volatile var begun = false; override fun text(pcm: FloatArray, lang: String): String { begun = true; on.countDown(); halt.await(); return "half" } }
        val q = reader.Session(long, "en") { true }; Thread { on.await(); q.cancel() }.start(); assertEquals("", q.text(FloatArray(9), 3L))
        assertFalse("dictation may go on", Reflex.whole("Type hello", apps)); assertFalse(Reflex.whole("Tap search", apps)); assertTrue(Reflex.whole("뒤로 가줘", apps)); reader.close()
    }
}
