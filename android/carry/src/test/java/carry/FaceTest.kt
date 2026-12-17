package carry

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class FaceTest {
    private val idle = Plan(Mode.IDLE, true, true, true, 5, "")
    private val ok = Facts(mic = true, notes = true, hands = true, models = true, fetching = false, fetchLine = "", brain = true, ears = true, loading = false, loadError = null, plan = idle)

    @Test fun awakeOnlyWhenEveryCheckPasses() {
        assertNull(Health.asleep(ok))
        for (bits in 1 until 256) {
            fun off(i: Int) = bits shr i and 1 == 1
            val f = ok.copy(mic = !off(0), hands = !off(1), models = !off(2), brain = !off(3), ears = !off(4), loading = off(5), notes = !off(7), plan = if (off(6)) idle.copy(mayThink = false) else idle)
            assertNotNull("$f", Health.asleep(f))
        }
        assertNotNull(Health.asleep(ok.copy(brain = false, loadError = "x")))
    }
    @Test fun saysWhatIsMissing() {
        assertEquals(Fix.ALLOW_MIC, Health.asleep(ok.copy(mic = false, hands = false))!!.fix); assertEquals(Fix.ACCESSIBILITY, Health.asleep(ok.copy(hands = false, models = false))!!.fix)
        assertEquals(Fix.DOWNLOAD, Health.asleep(ok.copy(models = false, brain = false))!!.fix); assertNull(Health.asleep(ok.copy(models = false, fetching = true))!!.fix)
        assertEquals("Model loading", Health.asleep(ok.copy(brain = false, loading = true))!!.reason); assertEquals(Fix.RETRY, Health.asleep(ok.copy(brain = false, loadError = "bad file"))!!.fix)
        assertEquals("never stuck without a way out", Fix.RETRY, Health.asleep(ok.copy(brain = false))!!.fix); assertEquals(Fix.RETRY, Health.asleep(ok.copy(ears = false))!!.fix)
        val saver = Policy.plan(Conditions(15, false, false, 0, false, false, 600_000)); assertEquals(Fix.WAKE, Health.asleep(ok.copy(brain = false, plan = saver))!!.fix)
        val low = Policy.plan(Conditions(80, false, false, 0, true, false, 600_000)); assertEquals("Other apps need the memory", Health.asleep(ok.copy(brain = false, plan = low))!!.reason)
        val hot = Policy.plan(Conditions(80, false, false, 3, false, false, 600_000)); assertEquals("Phone is too hot", Health.asleep(ok.copy(plan = hot))!!.reason)
    }
    private class Run(val face: Face = Face(RoboEyes(Random(1)))) { var t = 0L
        fun to(l: Look, ms: Long, each: (Long) -> Unit = {}) { val from = t; while (t - from < ms) { t += 20; face.step(l, t); each(t - from) } } }
    @Test fun sleepNeverOpensAndReadyDoes() {
        val r = Run(); r.to(Look.ASLEEP, 400); r.to(Look.ASLEEP, 20_000) { assertTrue(r.face.eyes.openness < 0.05f) }; r.to(Look.ASLEEP, 100)
        var peek = 0f; var dip = 1f
        r.to(Look.READY, 1000) { t -> val o = r.face.eyes.openness / 0.44f; if (t in 100..240) peek = maxOf(peek, o); if (t in 260..400) dip = minOf(dip, o) }
        assertEquals(0.35f, peek, 0.03f); assertTrue("dip $dip", dip < 0.12f); assertEquals(0.44f, r.face.eyes.openness, 0.01f)
        r.to(Look.ASLEEP, 120); assertTrue("falls asleep at once", r.face.eyes.openness < 0.06f)
    }
    @Test fun blinksOnlyWhenReady() {
        val r = Run(); r.to(Look.READY, 1000); var shut = 0; var was = false
        r.to(Look.READY, 60_000) { val s = r.face.eyes.openness < 0.05f; if (s && !was) shut++; was = s }
        assertTrue("$shut blinks a minute", shut in 8..15)
        r.to(Look.LISTENING, 500); r.to(Look.LISTENING, 20_000) { assertTrue(r.face.eyes.openness > 0.4f) }
    }
    @Test fun eyesStayOnScreen() {
        for ((side, half, down, up) in listOf(listOf(1f, 1.1f, 0.54f, 0.46f), listOf(0f, 0.5f, 0.9f, 0.9f))) for (l in Look.entries) {
            val r = Run(); r.face.size(side == 1f); r.to(Look.ASLEEP, 200)
            r.to(l, 1500) { for (left in listOf(true, false)) { val p = r.face.eyes.outline(left); for (i in p.indices step 2) { assertTrue("$l x ${p[i]}", p[i] > -half && p[i] + 0.03f < half); assertTrue("$l y ${p[i + 1]}", p[i + 1] > -up && p[i + 1] + 0.042f < down) } } }
        }
    }
    /** Pictures of the real drawing code for the motion review: one row per strip. */
    @Test fun drawsStrips() {
        val cell = 300; val high = 150; val out = StringBuilder(); var row = 0
        fun strip(name: String, r: Run, l: Look, times: List<Long>) {
            val y0 = row++ * (high + 26); var k = 0; val from = r.t
            val shots = HashMap<Long, String>(); fun shot() = listOf(true, false).joinToString("") { left -> val p = r.face.eyes.outline(left); val d = p.toList().chunked(2).joinToString(" ") { (x, y) -> "%.1f,%.1f".format(cell / 2 + x * high, high * 0.46 + y * high) }
                "<polygon points='$d' fill='#0000F0' transform='translate(${r.face.shadowX * high} ${r.face.shadowY * high})'/><polygon points='$d' fill='#1FFAFF'/>" }
            r.to(l, times.last()) { t -> if (t in times) shots[t] = shot() }; check(r.t - from == times.last())
            for (t in times) { val x0 = k++ * (cell + 6); out.append("<g transform='translate($x0 $y0)'><rect width='$cell' height='$high' fill='black'/>${shots[t]}<text x='4' y='${high + 16}' font-size='14' fill='#222'>$name ${t} ms</text></g>") }
        }
        val wake = Run(); wake.to(Look.ASLEEP, 1000); strip("ASLEEP", wake, Look.ASLEEP, listOf(600, 1200, 1800, 2400, 3000, 3600, 4200, 4800))
        strip("WAKE", wake, Look.READY, listOf(20, 40, 60, 80, 100, 180, 260, 280)); val w2 = Run(); w2.to(Look.ASLEEP, 1000); strip("WAKE", w2, Look.READY, listOf(300, 340, 400, 420, 440, 460, 500, 600))
        val w3 = Run(); w3.to(Look.ASLEEP, 1000); strip("WAKE", w3, Look.READY, listOf(620, 640, 660, 680, 700, 740, 800, 1000))
        val b = Run(Face(RoboEyes(Random(1)))); b.to(Look.READY, 1000); while (b.face.eyes.openness > 0.4f) b.to(Look.READY, 20); strip("BLINK", b, Look.READY, (1..8).map { it * 40L })
        for (l in listOf(Look.LISTENING, Look.TRANSCRIBING, Look.THINKING, Look.ACTING)) { val r = Run(); r.to(Look.READY, 1000); strip(l.name, r, l, listOf(20, 40, 60, 80, 120, 200, 400, 800)) }
        for (l in listOf(Look.DONE, Look.REFUSED, Look.FAILED, Look.STOPPED)) { val r = Run(); r.to(Look.ACTING, 1000); strip(l.name, r, l, if (l == Look.DONE || l == Look.FAILED) listOf(60, 120, 180, 240, 300, 420, 540, 800) else listOf(20, 40, 60, 80, 120, 200, 300, 400)) }
        File("build/face").mkdirs(); File("build/face/strips.svg").writeText("<svg xmlns='http://www.w3.org/2000/svg' width='${8 * (cell + 6)}' height='${row * (high + 26)}' font-family='Helvetica'>$out</svg>")
    }
}
