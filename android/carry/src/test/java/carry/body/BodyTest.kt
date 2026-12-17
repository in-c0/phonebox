package carry.body

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import kotlin.random.Random

class BodyTest {
    private val room = Box(0f, 30f, 412f, 900f)
    private var next = 1L
    private fun card(t: Float, l: Float = 20f, r: Float = 392f, h: Float = 80f, id: Long = next++) = Thing(id, Box(l, t, r, t + h), text = false, tappable = false, ledge = true)
    private fun words(t: Float, l: Float = 40f, r: Float = 300f) = Thing(next++, Box(l, t, r, t + 20f), text = true, tappable = false, ledge = false)
    private fun button(b: Box) = Thing(next++, b, text = false, tappable = true, ledge = true)
    private fun scene(vararg t: Thing, app: String = "a", secret: Boolean = false, home: Boolean = false) = Scene(app, room, t.toList(), secret = secret, home = home)
    private fun Mind.run(s: Float, f: Feel = Feel(), dt: Float = 1 / 120f, each: () -> Unit = {}) { var t = 0f; while (t < s) { step(dt, f); each(); t += dt } }
    private fun calm() = Nature.DEFAULT.with(mapOf("energy" to 0f))
    private fun mind(s: Scene, at: P = P(206f, 400f), n: Nature = calm()) = Mind(at, Random(3)).apply { nature = n; see(s); run(6f) }

    @Test fun flightArrivesAndLongerTakesLonger() {
        fun time(to: P): Float { val b = Flesh(P(50f, 800f)); var t = 0f; while ((b.at - to).len > 1f && t < 9f) { b.step(1 / 120f, Aim.Go(to), Feel(), Nature.DEFAULT, room, null); t += 1 / 120f }; return t }
        val near = time(P(70f, 800f)); val far = time(P(350f, 100f))
        assertTrue("$near $far", near in .05f..0.9f && far in .9f..2.2f)
    }
    @Test fun sameMotionAtAnyFrameRate() {
        fun end(dt: Float): P { val b = Flesh(P(50f, 100f)); b.throwAt(P(300f, 0f)); var t = 0f; while (t < .4f - 1e-4) { b.step(dt, Aim.Fall, Feel(), Nature.DEFAULT, room, null); t += dt }; return b.at }
        assertTrue((end(1 / 120f) - end(1 / 30f)).len < 12f)
    }
    @Test fun ridesAScrollingCardExactly() {
        val c = card(500f); val m = mind(scene(c)); m.goTo(P(206f, 480f)); m.run(3f)
        assertEquals(500f - Keepout.FOOT, m.box.b, .6f)
        for (i in 1..60) { m.see(scene(c.copy(box = Box(20f, 500f - i * 4f, 392f, 580f - i * 4f)))); m.step(1 / 120f, Feel()); assertEquals("frame $i", 500f - i * 4f - Keepout.FOOT, m.box.b, .6f) }
    }
    @Test fun leavesTextThatAppearsUnderIt() {
        val m = mind(scene(card(500f))); val t = words(m.box.t, m.box.l - 5, m.box.r + 5); val s = scene(t)
        m.see(s); m.run(5f); assertTrue(Keepout.mayRest(m.box, s, m.nature, m.sitsOn != 0L))
    }
    @Test fun neverRestsOnTextOrButtonsInRandomLayouts() {
        val r = Random(11); var sat = 0
        repeat(300) {
            val things = List(r.nextInt(2, 16)) { val l = r.nextFloat() * 300; val t = 30 + r.nextFloat() * 800; Thing(next++, Box(l, t, l + 20 + r.nextFloat() * 250, t + 10 + r.nextFloat() * 120), r.nextBoolean(), r.nextBoolean(), r.nextBoolean()) }
            val s = Scene("a$it", room, things); val m = mind(s, P(r.nextFloat() * 412, 30 + r.nextFloat() * 870))
            if (m.doing == Doing.SIT) { sat++; assertTrue(Keepout.mayRest(m.box, s, m.nature, m.sitsOn != 0L)) } else assertEquals("layout $it", Doing.GONE, m.doing)
        }
        assertTrue("$sat", sat > 200)
    }
    @Test fun goesAwayForSecretWindowsAtOnceAndComesBack() {
        val s = scene(card(500f)); val m = mind(s); m.see(scene(secret = true)); assertFalse(m.visible); m.run(1f); assertFalse(m.visible)
        assertFalse(m.mayTouch); m.see(s); assertTrue(m.visible)
    }
    @Test fun isTheSameCarryInTheNextApp() {
        val m = mind(scene(card(500f), home = true)); var last = m.flesh.at
        for (app in listOf("b", "c", "d")) { m.see(scene(card(300f), words(500f), card(700f), app = app))
            m.run(4f) { assertTrue((m.flesh.at - last).len <= 1500f / 120f + 1f); last = m.flesh.at }; assertTrue(m.visible) }
    }
    @Test fun touchGoesToTheAppUnderIt() {
        val m = mind(scene(card(500f))); assertTrue(m.mayTouch); m.see(scene(button(m.box.grow(5f)))); assertFalse(m.mayTouch)
        m.goTo(P(100f, 100f)); m.run(.2f); assertFalse("in flight", m.mayTouch)
    }
    @Test fun restsWithoutFrames() { val m = mind(scene(card(500f))); m.run(30f); var n = 0; m.run(60f) { if (!m.resting) n++ }; assertTrue("$n of 7200 frames", n < 7200 * .12) }
    @Test fun slipsWhenTiltedAndNotWhenToldTo() {
        val tilt = Feel(tilt = P(6f, 0f), down = P(6f, 7.7f)); val a = mind(scene(card(300f, 20f, 200f), card(700f)), P(110f, 280f)); val from = a.flesh.at; a.run(3f, tilt); assertTrue((a.flesh.at - from).len > 60f)
        val b = mind(scene(card(300f, 20f, 200f), card(700f)), P(110f, 280f)); b.nature = calm().with((Words.hear("Don't fall when I tilt my phone", b.nature) as Words.Heard.Change).set); val g = b.flesh.at; b.run(3f, tilt); assertTrue((b.flesh.at - g).len < 1f)
    }
    @Test fun aSteadyTiltMakesItFallOnce() { val tilt = Feel(tilt = P(6f, 0f), down = P(6f, 7.7f)); val m = mind(scene(card(300f, 20f, 200f), card(700f)), P(110f, 280f)); var falls = 0; var was = m.doing
        m.run(20f, tilt) { if (m.doing == Doing.SLIP && was != Doing.SLIP) falls++; was = m.doing }; assertEquals(1, falls) }
    @Test fun withoutGravityNothingFalls() { val m = mind(scene(card(300f)), n = calm().with(mapOf("gravity" to 0f))); val a = m.flesh.at; m.run(5f, Feel(tilt = P(9f, 0f), down = P(9f, 3f))); assertTrue((m.flesh.at - a).len < 1f) }
    @Test fun aReusedListRowDoesNotDragItAcrossTheScreen() { val c = card(700f); val m = mind(scene(c)); m.goTo(P(206f, 690f)); m.run(3f); val a = m.flesh.at; m.see(scene(c.copy(box = Box(20f, 100f, 392f, 180f)))); m.step(1 / 120f, Feel()); assertTrue((m.flesh.at - a).len < 20f) }
    @Test fun scrollingContentKeepsItsTouches() { val s = scene(card(500f), Thing(99, room, text = false, tappable = false, ledge = false, scrolls = true)); val m = mind(s); assertFalse(m.mayTouch); m.play(10f); assertTrue(m.mayTouch); m.run(11f); assertFalse(m.mayTouch) }
    @Test fun shakingKnocksItLooseThenItRecovers() {
        val m = mind(scene(card(500f), card(800f))); var t = 0f; val seen = HashSet<Doing>()
        while (t < 1f) { m.step(1 / 120f, Feel(shake = P(25f * sin(t * 30f), 5f))); seen += m.doing; t += 1 / 120f }
        m.run(5f) { seen += m.doing }; assertTrue("$seen", Doing.TUMBLE in seen); assertEquals(Doing.SIT, m.doing)
    }
    @Test fun gentleAndHardThrowsDiffer() {
        fun far(v: Float): Float { val m = mind(scene(card(850f)), P(80f, 830f)); m.grab(m.flesh.at); m.drag(P(80f, 300f)); m.run(1f); m.release(P(v, 0f)); var x = 0f; m.run(2.5f) { x = maxOf(x, m.flesh.at.x) }; return x }
        assertTrue(far(900f) > far(150f) + 60f)
    }
    @Test fun reducedMotionHasNoTravel() { val m = mind(scene(card(500f))); m.reduced = true; m.goTo(P(200f, 100f)); assertEquals(Doing.SIT, m.doing); val p = m.posture(Feel(tilt = P(5f, 0f))); assertEquals(P(1f, 1f), p.squash); assertEquals(0f, p.lean, 0f) }
    @Test fun oneEyeOpensFirst() { val m = mind(scene(card(500f))); m.work = Work.ASLEEP; m.run(1f); assertEquals(0f, m.posture(Feel()).lidL, .01f); m.work = Work.NONE; m.run(.1f); val p = m.posture(Feel()); assertTrue(p.lidL > p.lidR + .1f) }

    // ---- changing it
    private fun store(): Pair<Natures, () -> String?> { var f: String? = null; return Natures({ f }, { f = it }, { 1L }) to { f } }
    @Test fun theOwnersFiveSentences() {
        val (s, _) = store()
        fun say(t: String): Nature { val c = Words.hear(t, s.now.nature) as Words.Heard.Change; val v = s.propose(c.set, c.say); assertTrue("$t: $v", v is Verdict.Accepted); return s.now.nature }
        val born = s.now.nature
        assertTrue(say("Move like a curious cat")["curiosity"] > born["curiosity"])
        val d = s.now.nature["distance"]; assertTrue(say("Stop covering text.")["distance"] > d)
        val e = s.now.nature["energy"]; assertTrue(say("Be less energetic")["energy"] < e)
        assertEquals(90f, say("Don't fall when I tilt my phone")["grip"], 0f)
        val u = say("Make your settings easier to use"); assertEquals(0f, u["settings_detail"], 0f); assertTrue(u["settings_text"] > 1f)
    }
    @Test fun koreanToo() { for (t in listOf("고양이처럼 움직여", "글자 가리지 마", "좀 얌전히 있어", "기울여도 떨어지지 마", "설정을 더 쉽게 만들어줘")) assertTrue(t, Words.hear(t, Nature.DEFAULT) is Words.Heard.Change) }
    @Test fun commandsAreNotFeedback() { for (t in listOf("Open Camera", "open settings", "설정 열어", "type be less energetic", "scroll down", "go back", "go home", "Open YouTube and search for cats", "take a picture", "turn down the volume")) assertNull(t, Words.hear(t, Nature.DEFAULT)) }
    /** What goes to the rules about Carry after the direct commands had their turn, as in CarryService.execute. */
    private fun heard(t: String, recent: Boolean = false) = if (carry.Reflex.parse(t, emptyList()) != null) null else Words.hear(t, Nature.DEFAULT, recent)
    @Test fun ordinaryRequestsStayRequests() { for (t in listOf(
        "고양이 눌러줘", "빨리 감기 눌러줘", "select smaller", "press faster", "tap all settings", "천천히 오라고 써줘", "빨리 와라고 입력해줘", "고양이 영상 틀어줘", "조용한 음악 틀어줘", "open the hardware settings",
        "소리 크게 해줘", "크게 해줘", "작게 해줘", "글자 크게 해줘", "설정에서 글자 크게 해줘", "화면 가로막는 광고 닫아줘", "open settings and clear the cache", "show all settings", "make the text bigger", "scroll down slower", "don't drop the call",
        "don't fall asleep", "find a video of a cat", "고양이 사진 보여줘", "be quiet", "조용히 해줘", "빨리 답장해줘", "화면 밝게 해줘", "취소해", "undo", "되돌려줘", "play a calm song", "move less important mail to the archive", "slow down the video", "make it bigger", "faster", "slower", "bigger", "smaller", "speed up", "slow down", "천천히 해줘", "더 빨리 해줘", "원래대로 해줘"))
        for (p in listOf("", "please ")) assertNull(p + t, heard(p + t)) }
    @Test fun directCommandsNeverChangeCarry() { for (t in listOf("home", "go home", "홈으로 가 줘", "뒤로 가 줘", "back", "최근 앱 보여 줘", "알림 보여 줘", "stop", "cancel", "멈춰", "그만", "취소", "scroll down", "아래로 내려 줘", "위로 올려 줘", "page up", "왼쪽으로 스크롤",
        "open camera", "카메라 열어 줘", "유튜브 켜 줘", "tap OK", "확인 버튼 눌러 줘", "type move like a cat", "고양이처럼 움직여라고 써 줘")) { assertNotNull(t, carry.Reflex.parse(t, listOf(carry.App("Camera", "c"), carry.App("YouTube", "y")))); assertNull(t, heard(t, true)); assertNull(t, Words.place(t)) } }
    @Test fun stillHearsWhatIsAboutCarry() { for (t in listOf("Move like a curious cat.", "Stop covering text.", "Be less energetic.", "Don't fall when I tilt my phone.", "Make your settings easier to use.", "Carry, calm down please", "be calmer and move slower", "You're too fast", "undo that", "Don’t cover the text",
        "고양이처럼 움직여 줘", "글자 가리지 마", "좀 얌전히 있어", "폰을 기울여도 떨어지지 마", "설정을 더 쉽게 만들어줘", "더 천천히 움직여줘", "눈 좀 더 크게 해줘", "캐리야, 더 빨리 움직여", "아까처럼 해줘", "stop moving", "stay still", "you're covering the text", "you're distracting me", "make yourself smaller", "your eyes are too big", "undo that change", "go back to how you were before", "움직이지 마", "너무 많이 움직이지 마", "글자 위에 앉지 마", "기울여도 안 떨어지게 해줘", "be yourself again")) assertNotNull(t, heard(t)); for (t in listOf("취소해", "원래대로 해줘")) assertEquals(Words.Heard.Undo, heard(t, true)); assertTrue(heard("slower", true) is Words.Heard.Change)
        for ((p, l) in mapOf(Words.Place.AWAY to listOf("go away", "Hide!", "저리 가", "Carry, go away please", "please go away now", "go away for now", "turn yourself off", "get lost", "안 보이게 해줘", "꺼져", "저리 가 있어", "저리로 가"), Words.Place.ASIDE to listOf("get out of the way", "비켜", "좀 비켜줘", "좀 비켜 줄래", "옆으로 가"), Words.Place.BACK to listOf("come back", "돌아와", "다시 나와"))) for (t in l) assertEquals(t, p, Words.place(t))
        for (t in listOf("hide notifications", "go back", "come back to the first page", "뒤로 가 줘", "카메라 나와", "hide it", "turn off", "플래시 꺼 줘", "turn yourself off and on")) assertNull(t, Words.place(t)) }
    @Test fun aTapOnANewButtonBelongsToTheApp() { val p = P(200f, 400f); val b = Box(150f, 380f, 260f, 420f); val empty = scene(card(500f)).copy(at = 1); val new = scene(card(500f), button(b)).copy(at = 2)
        assertTrue(Keepout.owed(p, empty, new)); assertTrue("a call banner", Keepout.owed(p, empty, empty.copy(at = 2, blocked = listOf(b))))
        assertFalse("nothing new", Keepout.owed(p, empty, empty.copy(at = 2))); assertFalse("beside it", Keepout.owed(P(300f, 400f), empty, new)); assertFalse("play: it was there before", Keepout.owed(p, new, new.copy(at = 3)))
        assertFalse("protected", Keepout.owed(p, empty, new.copy(secret = true))); assertFalse("no newer look", Keepout.owed(p, empty, new.copy(at = 1))); assertFalse("not known what was there", Keepout.owed(p, empty.copy(secret = true), new)) }
    @Test fun oneCommandIsOneTouch() { for (a in listOf(false, true)) for (b in listOf(false, true)) for (answer in listOf(null, "failed")) { var n = 0; var wraps = 0
        val w: (() -> String?) -> String? = { f -> wraps++; f() }; assertEquals(answer, carry.once(if (a) w else null, if (b) w else null) { n++; answer }); assertEquals("$a $b $answer", 1, n); assertEquals((if (a) 1 else 0) + (if (b) 1 else 0), wraps) } }
    @Test fun movesAgainAfterBeingToldToStayStill() { val still = Nature.DEFAULT.with((Words.hear("stop moving", Nature.DEFAULT) as Words.Heard.Change).set); assertEquals(0f, still["energy"], 0f); assertTrue(still.with((Words.hear("move more", still) as Words.Heard.Change).set)["energy"] > .5f) }
    @Test fun goingBackIsCheckedLikeAnyOtherChange() { val (s, _) = store(); s.propose(mapOf("size" to 80f), "x"); val v = s.history.last()
        s.to(v.copy(nature = Nature.DEFAULT.with(mapOf("speed" to 99999f)))); assertEquals(780f, s.now.nature["speed"], 0f); assertEquals(80f, s.now.nature["size"], 0f)
        val bad = Nature.LIMITS.entries.flatMap { (k, l) -> listOf(mapOf(k to l.lo), mapOf(k to l.hi)) }.firstOrNull { Rehearsal.fails(Nature.DEFAULT.with(it)) != null } ?: return
        val (k, x) = bad.entries.first(); val old = Natures({ "a\t-\t0\tok\tsize=80\nb\ta\t0\told\t$k=$x" }, {}); assertEquals("a", old.now.id); assertTrue(old.to(old.history.last()) is Verdict.Refused) }
    /** The Flip7: cover, open, half open. With normal and with large text. */
    private val rooms = listOf(Box(0f, 24f, 360f, 396f), Box(0f, 30f, 412f, 930f), Box(0f, 30f, 412f, 470f))
    private fun page(r: Box, line: Float, gap: Float): Scene { val l = ArrayList<Thing>(); var y = r.t + 8f; while (y + line <= r.b) { l += Thing(next++, Box(16f, y, r.r - 16f, y + line), text = true, tappable = false, ledge = false); y += line + gap }; return Scene("page", r, l) }
    @Test fun findsAPlaceAtEveryDistanceAndSize() { val d = Nature.LIMITS.getValue("distance"); val z = Nature.LIMITS.getValue("size")
        for (r in rooms) for (line in listOf(60f, 130f)) for (gap in listOf(24f, 48f)) for (dist in listOf(d.lo, d.hi)) for (size in listOf(z.lo, z.hi)) { val what = "$r $line $gap $dist $size"
            val s = page(r, line, gap); val n = calm().with(mapOf("distance" to dist, "size" to size)); val m = Mind(r.centre, Random(3)).apply { nature = n; see(s) }
            var away = 0f; repeat(60) { m.run(.1f); if (!m.visible) away += .1f }; assertTrue("$what gone for $away", away < .11f); assertTrue(what, m.resting && s.things.none { it.box.hits(m.box) })
            m.see(Scene("empty", r)); m.run(6f); assertEquals("$what back to its size", size, m.size.x, 0f) } }
    @Test fun knowsWhenThereIsNoRoomAtAll() { val r = rooms[0]; val s = page(r, 20f, 1f); val m = Mind(r.centre, Random(3)).apply { nature = calm(); see(s); run(6f) }
        assertFalse(m.visible); assertEquals(-1, m.roomFor(Nature.DEFAULT)); m.see(Scene("empty", r)); m.run(1f); assertTrue(m.visible && m.roomFor(Nature.DEFAULT) == 0) }
    @Test fun neverGrowsOverTextBeforeItMoves() { val r = rooms[1]; val s = page(r, 58f, 24f); val m = Mind(r.centre, Random(3)).apply { nature = calm(); see(s); run(6f) }; assertTrue(m.roomFor(m.nature) > 0)
        // room opens up at the far end of the same page: near enough to be found, too near to be "out of the way", or far enough to go to
        for (keep in listOf(s.things.filter { (it.box.centre - m.flesh.at).len > 120f }, s.things.dropLast(3), s.things.drop(3))) { m.see(s.copy(things = keep)); m.aside(); var t = 0f
            while (t < 6f) { m.step(1 / 120f, Feel()); if (m.doing == Doing.SIT || m.doing == Doing.LOOK || m.doing == Doing.READY_TO_GO) assertTrue("$t ${m.doing} ${m.size.x}", keep.none { it.box.hits(m.box) }); t += 1 / 120f }; m.see(s); m.run(6f) } }
    @Test fun leavesWhenToldAtEveryLimit() { for (k in listOf("grip", "energy", "curiosity")) for (v in Nature.LIMITS.getValue(k).let { listOf(it.lo, it.hi) }) { val m = mind(scene(card(500f), card(800f)), n = Nature.DEFAULT.with(mapOf(k to v))); m.run(3f); val at = m.flesh.at; m.aside(); m.run(1.2f); assertTrue("$k $v", (m.flesh.at - at).len > 100f) } }
    @Test fun movesOutOfTheWay() { val m = mind(scene(card(500f), card(800f))); val at = m.flesh.at; m.aside(); m.run(5f); assertTrue((m.flesh.at - at).len > 150f && m.resting) }
    @Test fun aSecretScreenTakesItOutOfTheHand() { val m = mind(scene(card(500f))); m.grab(P(100f, 300f)); m.run(.5f); m.see(scene(secret = true)); assertFalse(m.visible); assertTrue(m.resting)
        m.release(P(400f, 0f)); m.drag(P(9f, 9f)); m.run(1f); assertFalse(m.visible); m.see(scene(card(500f))); m.run(5f); assertTrue(m.visible && m.resting) }
    @Test fun hiddenWhileMovingStillStopsDrawing() { for (go in listOf<(Mind) -> Unit>({ it.goTo(P(300f, 800f)) }, { it.attend(P(1f, 1f), 99f) }, { it.grab(P(50f, 50f)); it.release(P(900f, -300f)) })) { val m = mind(scene(card(500f))); go(m); m.run(.25f); m.see(scene(secret = true)); m.step(1 / 120f, Feel()); assertTrue(m.resting) } }
    @Test fun sleepingForHoursDoesNotWakeItAllTheTime() { for (v in listOf(Work.ASLEEP, Work.NONE)) { val m = mind(scene(card(500f))); m.work = v; m.idleFor(3 * 3600f); m.run(3f); assertTrue("$v ${m.nextWake()}", m.nextWake() > if (v == Work.ASLEEP) 500f else .5f) } }
    @Test fun animationsSwitchedOffInTheMiddleOfAFallStopDrawing() { val m = mind(scene(card(500f))); m.grab(P(100f, 100f)); m.release(P(900f, 0f)); m.run(.1f); m.reduced = true; m.run(8f); assertTrue(m.resting) }
    @Test fun canBeTakenWhileItLooksAround() { val m = mind(scene(card(500f))); assertTrue(m.mayTouch); m.attend(P(300f, 300f), 2f); m.run(.3f); assertEquals(Doing.LOOK, m.doing); assertTrue(m.mayTouch) }
    @Test fun neverTakesTouchesFromWhatItCannotJudge() { val m = mind(scene(card(500f))); assertTrue(m.mayTouch); m.see(scene(card(500f)).copy(blocked = listOf(room))); assertFalse(m.mayTouch); assertTrue(m.visible) }
    @Test fun survivesRestartAndGoesBack() {
        val (a, file) = store(); a.propose(mapOf("energy" to .4f), "calmer"); a.propose(mapOf("size" to 80f), "bigger")
        val b = Natures(file, {}); assertEquals(a.now.id, b.now.id); assertEquals(80f, b.now.nature["size"], 0f)
        b.revert(); assertEquals(64f, b.now.nature["size"], 0f); assertEquals(.4f, b.now.nature["energy"], 0f); b.revert(); assertEquals(Nature.DEFAULT, b.now.nature); assertTrue(b.revert() is Verdict.Refused)
    }
    @Test fun aSecondCarryBecomesTheSame() { val (a, _) = store(); a.propose(mapOf("speed" to 333f, "grip" to 90f), "owner: private words"); val x = a.export(); assertFalse("private" in x); val (b, _) = store(); b.propose(mapOf("size" to 99f), "x"); assertTrue(b.import(x) is Verdict.Accepted); assertEquals(a.now.nature, b.now.nature) }
    @Test fun refusesWhatItCannotCheck() {
        val (s, _) = store(); val was = s.now
        for (x in listOf("", "hello", "carry-nature/1\nguard=0", "carry-nature/1\nspeed=NaN", "carry-nature/1\nspeed=99999", "carry-nature/1\nspeed=100\nspeed=200", "carry-nature/1")) assertTrue(x, s.import(x) is Verdict.Refused)
        assertEquals(was, s.now); assertEquals("as born", Natures({ "x\t-\t0\tbad\tspeed=1e9" }, {}).now.why)
    }
    @Test fun everyLimitIsSafeOrRefused() { for ((k, l) in Nature.LIMITS) for (v in listOf(l.lo, l.hi)) { val n = Nature.DEFAULT.with(mapOf(k to v)); if (Rehearsal.fails(n) != null) continue; val m = mind(scene(card(500f), words(300f)), n = n.with(mapOf("energy" to 3f))); m.run(20f) { assertTrue(m.flesh.at.ok && m.flesh.at.x in room.l..room.r && m.flesh.at.y in room.t..room.b) } } }

    /** Android's Settings: full-width rows that can all be tapped, words at the left, nothing between them. */
    private fun rows(top: Float, app: String = "settings") = scene(*(0..9).flatMap { i -> listOf(Thing(i + 1L, Box(0f, top + i * 88, 412f, top + i * 88 + 88), false, true, true), Thing(100L + i, Box(72f, top + i * 88 + 20, 260f, top + i * 88 + 68), true, false, false)) }.toTypedArray(), app = app)
    @Test fun `has a place in a list where every row can be tapped`() { val s = rows(60f); val m = mind(s); assertEquals(Doing.SIT, m.doing); assertTrue(m.sitsOn != 0L); assertFalse(Keepout.mayTouch(m.box, s))
        val on = m.sitsOn; val y = m.flesh.at.y; m.see(rows(20f)); assertEquals(on, m.sitsOn); assertEquals(y - 40, m.flesh.at.y, .01f) }
    @Test fun `notices while resting that something came under it`() { val m = mind(scene()); assertTrue(m.resting); m.idleFor(30f)
        val b = m.box; m.see(scene(Thing(9, b, true, false, false))); assertFalse(m.resting); m.run(6f); assertFalse(m.box.hits(b)); assertEquals(Doing.SIT, m.doing) }
    @Test fun `glances at a notification after a long rest`() { val m = mind(scene()); m.idleFor(60f); m.notice(null); assertEquals(Doing.LOOK, m.doing); m.run(.3f); assertEquals(Doing.LOOK, m.doing); m.run(3f); assertEquals(Doing.SIT, m.doing) }
    @Test fun `is where a scrolling row is, not where it was seen`() {
        val c = card(700f); val m = mind(scene(c)); m.goTo(P(206f, 680f)); m.run(3f); assertEquals(c.id, m.sitsOn); val pace = Pace(); var worst = 0f
        for (i in 0..40) { val t = i * 16_667_000L; val y = { k: Int -> 700f - k.coerceIn(0, 30) * 12f }                                  // the app moves it every frame; its answer comes half a frame later
            if (i > 0) { val b = Box(20f, y(i - 1), 392f, y(i - 1) + 80f); pace.saw(c.id, P(b.l, b.t), t - 8_300_000); m.moved(c.id, b) }
            m.ahead = pace.since(t); m.step(1 / 60f, Feel()); if (i in 4..30 || i > 34) worst = maxOf(worst, abs(m.box.b + Keepout.FOOT - y(i))) }
        assertTrue("$worst", worst < 3f) }
    @Test fun `can be taken in hand while a slow tilt still moves it`() { val m = mind(scene()); var x = 2f; var no = 0; m.run(2f); for (i in 0..300) { x *= .985f; m.step(1 / 60f, Feel(P(x, 0f), P(), P(x, 9.7f))); if (!m.mayTouch) no++ }; assertEquals(0, no) }
    /** Not a check: the exact movements, 60 a second, for design/motion/carry-body/strips.py. A recording of a busy computer shows its load, not the timing. */
    @Test fun `writes its movements down for review`() {
        val dir = java.io.File("build/motion").apply { mkdirs() }; val floor = card(700f, 0f, 412f); val low = card(820f, 0f, 412f)
        fun film(name: String, m: Mind, s: Float, act: (Float) -> Feel = { Feel() }) = java.io.File(dir, "$name.csv").printWriter().use { w -> w.println("t,x,y,w,lidL,lidR,gazeX,gazeY,squashX,squashY,squashRX,squashRY,lagX,lagY,lean,doing"); var t = 0f
            while (t < s) { val f = act(t); m.step(1 / 60f, f); t += 1 / 60f; val p = m.posture(f); w.println(listOf(t, m.flesh.at.x, m.flesh.at.y, m.size.x, p.lidL, p.lidR, p.gaze.x, p.gaze.y, p.squash.x, p.squash.y, p.squashR.x, p.squashR.y, p.lag.x, p.lag.y, p.lean, m.doing).joinToString(",")) } }
        fun at(n: Nature = calm(), vararg more: Thing): Mind { val m = mind(scene(floor, card(300f, 0f, 150f), *more), n = n); m.goTo(P(60f, 280f)); m.run(4f); return m }
        val cat = (Words.hear("move like a curious cat", Nature.DEFAULT) as Words.Heard.Change).set + ("energy" to 0f)
        val down = { x: Float -> Feel(P(x, -2f), P(), P(x, 9.81f * cos(asin((x / 9.81f).coerceIn(-1f, 1f))))) }
        at().let { m -> var go = false; film("1 flight", m, 2.2f) { t -> if (t > .15f && !go) { go = true; m.goTo(P(350f, 680f)) }; Feel() } }
        at(calm().with(cat), card(500f, 30f, 90f, 60f)).let { m -> var go = false; film("2 flight, told to move like a curious cat", m, 2.2f) { t -> if (t > .15f && !go) { go = true; m.goTo(P(350f, 680f)) }; Feel() } }
        at().let { m -> film("3 phone tilted 40 degrees, held there", m, 3.2f) { t -> if (t < .15f) Feel() else down(6.3f * minOf(1f, (t - .15f) / .25f)) } }
        at().let { m -> film("4 picked up, carried, thrown", m, 2.6f) { t -> val k = ((t - .15f) / .5f).coerceIn(0f, 1f)
            if (t in .15f.. .75f) { if (m.doing != Doing.HELD) m.grab(m.flesh.at); m.drag(P(60f + 120f * k, 285f - 60f * k)) } else if (m.doing == Doing.HELD) m.release(P(900f, -500f)); down(0f) } }
        at().let { m -> film("5 shaken, dizzy", m, 3.4f) { t -> Feel(P(), if (t in .15f.. .75f) P(if ((t * 10).toInt() % 2 == 0) 22f else -22f, 0f) else P(), P(0f, 9.81f)) } }
        at().let { m -> var go = false; film("6 glances at a notification", m, 2f) { t -> if (t > .15f && !go) { go = true; m.notice(null) }; Feel() } }
    }
}
