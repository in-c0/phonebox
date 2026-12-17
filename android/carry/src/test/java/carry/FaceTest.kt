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
        for ((side, half, down, up) in listOf(listOf(1f, 1.1f, 0.67f, 0.33f), listOf(1f, 0.75f, 0.54f, 0.46f), listOf(0f, 0.5f, 0.9f, 0.9f))) for (l in Look.entries) {
            val r = Run(); r.face.level = 1f; r.face.size(side == 1f); r.to(Look.ASLEEP, 200)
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
        for (l in listOf(Look.LISTENING, Look.TRANSCRIBING, Look.UNDERSTOOD, Look.WAITING, Look.THINKING, Look.ACTING)) { val r = Run(); r.to(Look.READY, 1000); strip(l.name, r, l, listOf(20, 40, 60, 80, 120, 200, 400, 800)) }
        for (l in listOf(Look.CHECKING, Look.DONE, Look.UNSURE, Look.REFUSED, Look.FAILED, Look.STOPPING, Look.STOPPED)) { val r = Run(); r.to(Look.ACTING, 1000); strip(l.name, r, l, if (l == Look.DONE || l == Look.FAILED) listOf(60, 120, 180, 240, 300, 420, 540, 800) else listOf(20, 40, 60, 80, 120, 200, 300, 400)) }
        File("build/face").mkdirs(); File("build/face/strips.svg").writeText("<svg xmlns='http://www.w3.org/2000/svg' width='${8 * (cell + 6)}' height='${row * (high + 26)}' font-family='Helvetica'>$out</svg>")
    }
    @Test fun everyStateSaysItself() {
        assertEquals("a word of its own", State.entries.size, State.entries.map { it.word }.toSet().size)
        assertEquals("Say a command", Status(State.LISTENING).line(0)); assertEquals("Hearing you", Status(State.LISTENING).line(0, true))
        assertEquals("“Turn on Wi-Fi”\nStep 3 · 24 s", Status(State.THINKING, "Step 3", "Turn on Wi-Fi", 1_000).line(25_500)); assertEquals("Loading", Status(State.WAITING, "Loading", since = 1_000).line(1_900))
        assertEquals("“Open camera”", Status(State.UNDERSTOOD, words = "Open camera").line(9_000))
        for (s in listOf(State.LISTENING, State.READING, State.THINKING, State.STOPPING, State.READY)) assertFalse("$s is never over by itself", Status(s).over(10_000_000))
        assertFalse(Status(State.DONE, since = 100).over(5_099)); assertTrue(Status(State.DONE, since = 100).over(5_100))
    }
    /** The panel and the face screen as the app lays them out, with its real eyes and texts, for the visual review. Text widths are the Mac's, not the phone's. */
    @Test fun drawsStatus() {
        val k = 2.0; val out = StringBuilder()
        fun eyes(l: Look, cx: Double, cy: Double, size: Double, side: Boolean, level: Float = 0.5f): String { val r = Run(); r.face.size(side); r.face.level = level; r.to(if (l == Look.READY) Look.ACTING else l, 200); r.to(l, 900)
            return listOf(true, false).joinToString("") { left -> val d = r.face.eyes.outline(left).toList().chunked(2).joinToString(" ") { (x, y) -> "%.1f,%.1f".format(cx + x * size, cy + y * size) }
                "<polygon points='$d' fill='#0000F0' transform='translate(${r.face.shadowX * size} ${r.face.shadowY * size})'/><polygon points='$d' fill='#1FFAFF'/>" } }
        fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;")
        fun wrap(t: String, chars: Int) = t.split("\n").flatMap { l -> val o = ArrayList<String>(); for (w in l.split(" ")) if (o.isEmpty() || o.last().length + w.length >= chars) o += w else o[o.size - 1] = o.last() + " " + w; o }
        fun stop(x: Double, y: Double, w: Double, t: String, off: Boolean = false) = "<g opacity='${if (off) 0.4 else 1.0}'><rect x='${x * k}' y='${y * k}' width='${w * k}' height='${56 * k}' rx='${10 * k}' fill='black' stroke='#1FFAFF' stroke-width='${1.5 * k}'/><text x='${(x + w / 2) * k}' y='${(y + 34) * k}' font-size='${16 * k}' font-weight='600' fill='#1FFAFF' text-anchor='middle'>$t</text></g>"
        val w = "Turn on Wi-Fi"
        val shown = listOf(Triple(Status(State.LISTENING), false, 0L), Triple(Status(State.LISTENING), true, 0L), Triple(Status(State.READING, "Reading your words"), false, 0L), Triple(Status(State.UNDERSTOOD, words = w), false, 0L), Triple(Status(State.WAITING, "Starting the model", w), false, 18_000L),
            Triple(Status(State.THINKING, "Step 3", w), false, 24_000L), Triple(Status(State.ACTING, "Click the Wi-Fi toggle switch to turn it on.", w), false, 0L), Triple(Status(State.STOPPING, "Finishing the current operation", w), false, 0L), Triple(Status(State.STOPPED, "Nothing was done", w), false, 0L),
            Triple(Status(State.DONE, "Camera is open", "Open camera"), false, 0L), Triple(Status(State.FAILED, "No app called “netflix”", "Open Netflix"), false, 0L), Triple(Status(State.BLOCKED, "“Pay now” is yours to press", "Tap pay now"), false, 0L), Triple(Status(State.WAKING, "Model loading"), false, 0L), Triple(Status(State.NOT_READY, "Accessibility is off"), false, 0L), Triple(Status(State.CHECKING, "Is Camera open?", "Open camera"), false, 0L), Triple(Status(State.UNSURE, "I could not check the result. Please look.", w), false, 0L),
            Triple(Status(State.ACTING, "설정 여는 중", "설정 열어줘"), false, 0L), Triple(Status(State.FAILED, "No app called “netflix”"), true, -1L), Triple(Status(State.BLOCKED, "“Pay now” is yours to press"), true, -1L))
        for ((i, p) in shown.withIndex()) { val (s, heard, at) = p; val x = 20 + i % 2 * 350.0; val y = 20 + i / 2 * 165.0; val small = at < 0; val q = if (small) 8.0 else 12.0; val lines = wrap(if (small) s.detail else s.line(at, heard), 36); val active = !s.state.finished; val row = if (active || s.state.lingers) 56.0 else 40.0
            out.append("<rect x='${x * k}' y='${y * k}' width='${328 * k}' height='${(2 * q + row + 24 * lines.size) * k}' rx='${20 * k}' fill='black'/>").append(eyes(s.state.look, (x + q + 30) * k, (y + q + row / 2 - 20 + 40 * 0.46) * k, 40 * k, true, if (heard) 0.9f else 0.05f))
            out.append("<text x='${(x + q + 72) * k}' y='${(y + q + row / 2 + 7) * k}' font-size='${20 * k}' font-weight='600' fill='white'>${s.state.word}</text>")
            lines.forEachIndexed { n, l -> out.append("<text x='${(x + q) * k}' y='${(y + q + row + 18 + 24 * n) * k}' font-size='${18 * k}' fill='#BFBFBF'>${esc(l)}</text>") }
            if (active || s.state.lingers) out.append(stop(x + 328 - q - 80, y + q, 80.0, if (active) "Stop" else "Close", s.state == State.STOPPING)) }
        File("build/face").mkdirs(); File("build/face/panel.svg").writeText("<svg xmlns='http://www.w3.org/2000/svg' width='${720 * k}' height='${1660 * k}' font-family='Roboto, Helvetica Neue'><rect width='100%' height='100%' fill='#D8D4CC'/>$out</svg>")
        out.clear()
        fun face(x: Double, y: Double, fw: Double, fh: Double, s: Status, at: Long, heard: Boolean, button: String) { val side = fw > fh; val low = fh < 600; val m = minOf(fw, fh); val c = y + fh * (if (low) 0.33 else 0.42); var ty = c + m * (if (side) 0.30 else 0.25)
            out.append("<rect x='${x * k}' y='${y * k}' width='${fw * k}' height='${fh * k}' fill='black'/>").append(eyes(s.state.look, (x + fw / 2) * k, c * k, m * k, side, 0.9f))
            out.append("<text x='${(x + fw / 2) * k}' y='${(ty + 27) * k}' font-size='${30 * k}' font-weight='600' fill='white' text-anchor='middle'>${s.state.word}</text>"); ty += 36
            for (l in wrap(s.line(at, heard).let { if (low) it.replace("\n", " · ") else it }, if (side) 60 else if (low) 32 else 40)) { out.append("<text x='${(x + fw / 2) * k}' y='${(ty + 18) * k}' font-size='${(if (low) 22 else 20) * k}' fill='#BFBFBF' text-anchor='middle'>${esc(l)}</text>"); ty += if (low) 27 else 24 }
            if (button.isNotEmpty()) { out.append(stop(x + fw / 2 - maxOf(56.0, button.length * 5.0 + 10), y + fh - 56 - (if (low) 14 else 200), maxOf(112.0, button.length * 10.0 + 20), button, s.state == State.STOPPING)); assertTrue("${s.state} text above the button", ty <= y + fh - 56 - (if (low) 14 else 200)) }; assertTrue("${s.state} fits", ty + 12 <= y + fh) }
        val f = listOf(Triple(Status(State.ASLEEP, "Model unloaded by battery saver"), 0L, "Wake up"), Triple(Status(State.NOT_READY, "Accessibility is off"), 0L, "Enable accessibility"), Triple(Status(State.READY), 0L, ""), Triple(Status(State.LISTENING), 0L, "Stop"), Triple(Status(State.READING, "Reading your words"), 0L, "Stop"), Triple(Status(State.UNDERSTOOD, words = w), 0L, "Stop"), Triple(Status(State.WAITING, "Starting the model", w), 18_000L, "Stop"),
            Triple(Status(State.THINKING, "Step 3", w), 24_000L, "Stop"), Triple(Status(State.ACTING, "Opening Camera", "Open camera"), 0L, "Stop"), Triple(Status(State.CHECKING, "Is Camera open?", "Open camera"), 0L, "Stop"), Triple(Status(State.STOPPING, "Finishing the current operation", w), 3_000L, "Stop"), Triple(Status(State.STOPPED, "Nothing was done", w), 0L, ""), Triple(Status(State.DONE, "Camera is open", "Open camera"), 0L, ""), Triple(Status(State.UNSURE, "I could not check the result. Please look.", w), 0L, ""), Triple(Status(State.FAILED, "No app called “netflix”", "Open Netflix"), 0L, ""), Triple(Status(State.BLOCKED, "“Pay now” is yours to press", "Tap pay now"), 0L, ""))
        f.forEachIndexed { i, (s, at, b) -> face(20 + i % 8 * 430.0, 20.0 + i / 8 * 980, 411.0, 960.0, s, at, true, b) }
        f.forEachIndexed { i, (s, at, b) -> face(20 + i % 5 * 700.0, 1990.0 + i / 5 * 430, 680.0, 411.0, s, at, true, b) }
        f.forEachIndexed { i, (s, at, b) -> face(20 + i % 8 * 430.0, 3730.0 + i / 8 * 430, 365.0, 403.0, s, at, true, b) }     // about the size of the Flip7's cover
        File("build/face/face.svg").writeText("<svg xmlns='http://www.w3.org/2000/svg' width='${3520 * k}' height='${4600 * k}' font-family='Roboto, Helvetica Neue'><rect width='100%' height='100%' fill='#888'/>$out</svg>")
    }
    /** No two states may look alike in a still picture: overlap of the two shapes, 1 means the same. */
    @Test fun statesDiffer() {
        fun shape(l: Look): Set<Int> { val r = Run(); r.face.size(true); r.face.level = 0.3f; r.to(Look.ACTING, 200); r.to(l, 1200); val on = HashSet<Int>()
            for (left in listOf(true, false)) { val p = r.face.eyes.outline(left).toList().chunked(2); for (gy in 0 until 100) for (gx in 0 until 150) { val x = (gx - 75) / 100f; val y = (gy - 50) / 100f; var inside = false; var j = p.size - 1
                for (i in p.indices) { if (p[i][1] > y != p[j][1] > y && x < (p[j][0] - p[i][0]) * (y - p[i][1]) / (p[j][1] - p[i][1]) + p[i][0]) inside = !inside; j = i }; if (inside) on += gy * 150 + gx } }
            return on }
        val all = Look.entries.associateWith { shape(it) }; val same = ArrayList<String>(); val near = ArrayList<Pair<Float, String>>()
        for (a in Look.entries) for (b in Look.entries) if (a < b) { val o = all[a]!!.intersect(all[b]!!).size / all[a]!!.union(all[b]!!).size.toFloat(); near += o to "$a $b"; if (o > 0.75f) same += "$a $b $o" }
        println("CLOSEST " + near.sortedByDescending { it.first }.take(8)); assertTrue("$same", same.isEmpty())
    }
}
