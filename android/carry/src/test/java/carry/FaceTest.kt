package carry

import org.junit.Assert.*
import org.junit.Test
import java.io.File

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
    private class Run { val eyes = EyeMotion(); var t = 0L; var level = .4f; var now = eyes.sample(Look.ASLEEP, 0, false)
        fun to(l: Look, ms: Long, each: (Long) -> Unit = {}) { val from = t; while (t - from < ms) { t += 20; now = eyes.sample(l, t, false, level); each(t - from) } }
        /** Shapes as the panel draws them: x right, y down, lids then pupil for each eye. */
        fun svg(cx: Double, cy: Double, scale: Double) = now.joinToString("") { e ->
            fun d(p: FloatArray) = p.toList().chunked(2).joinToString(" ") { (x, y) -> "%.1f,%.1f".format(cx + x * scale, cy - y * scale) }
            val c = "rgb(%d,%d,%d)".format((255 * e[11]).toInt(), (247 * e[11]).toInt(), (227 * e[11]).toInt())
            "<polygon points='${d(EyeMotion.lids(e))}' fill='$c'/><polygon points='${d(EyeMotion.pupil(e))}' fill='black' opacity='${EyeMotion.pupilStrength(e)}'/>" } }
    /** Limits in the eyes' own units: half the width and height of the panel's eyes, and of the narrowest face screen. */
    @Test fun eyesStayOnScreen() {
        for (l in Look.entries) { val r = Run(); r.level = 1f; r.to(Look.ACTING, 400)
            r.to(l, 1500) { for (e in r.now) { val p = EyeMotion.lids(e); for (i in p.indices step 2) { assertTrue("$l x ${p[i]}", p[i] > -.36f && p[i] < .36f); assertTrue("$l y ${p[i + 1]}", p[i + 1] > -.25f && p[i + 1] < .25f) } } } }
    }
    @Test fun voiceMovesTheEyes() {
        fun high(l: Float): Float { val r = Run(); r.level = l; r.to(Look.LISTENING, 1000); return r.now[0][3] }
        assertTrue(high(1f) > high(0f) * 1.2f)
    }
    /** Pictures of the real poses for the motion review: one row per strip. */
    @Test fun drawsStrips() {
        val cell = 300; val high = 150; val out = StringBuilder(); var row = 0
        fun strip(r: Run, l: Look, times: List<Long>, name: String = l.name) { val y0 = row++ * (high + 26); val shots = HashMap<Long, String>(); r.to(l, times.last()) { t -> if (t in times) shots[t] = r.svg(cell / 2.0, high / 2.0, 1.28 * 190) }
            times.forEachIndexed { k, t -> out.append("<g transform='translate(${k * (cell + 6)} $y0)'><rect width='$cell' height='$high' fill='black'/>${shots[t]!!}<text x='4' y='${high + 16}' font-size='14' fill='#222'>$name ${t} ms</text></g>") } }
        for (l in Look.entries - Look.ASLEEP) { val r = Run(); r.to(if (l == Look.READY) Look.ACTING else if (l < Look.THINKING) Look.READY else Look.THINKING, 1500); strip(r, l, listOf(20, 60, 100, 140, 180, 220, 260, 600)) }
        val w = Run(); strip(w, Look.READY, listOf(140, 260, 360, 440, 520, 660, 760, 1120), "WAKE"); strip(w, Look.ASLEEP, listOf(20, 40, 60, 80, 100, 120, 400, 800))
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
        fun eyes(l: Look, cx: Double, cy: Double, scale: Double, level: Float = 0.5f): String { val r = Run(); r.level = level; if (l != Look.ASLEEP) r.to(Look.ACTING, 400); r.to(l, 1500); return r.svg(cx, cy, scale) }
        fun esc(t: String) = t.replace("&", "&amp;").replace("<", "&lt;")
        fun wrap(t: String, chars: Int) = t.split("\n").flatMap { l -> val o = ArrayList<String>(); for (w in l.split(" ")) if (o.isEmpty() || o.last().length + w.length >= chars) o += w else o[o.size - 1] = o.last() + " " + w; o }
        fun stop(x: Double, y: Double, w: Double, t: String, off: Boolean = false) = "<g opacity='${if (off) 0.4 else 1.0}'><rect x='${x * k}' y='${y * k}' width='${w * k}' height='${56 * k}' rx='${10 * k}' fill='black' stroke='#1FFAFF' stroke-width='${1.5 * k}'/><text x='${(x + w / 2) * k}' y='${(y + 34) * k}' font-size='${16 * k}' font-weight='600' fill='#1FFAFF' text-anchor='middle'>$t</text></g>"
        val w = "Turn on Wi-Fi"
        val shown = listOf(Triple(Status(State.LISTENING), false, 0L), Triple(Status(State.LISTENING), true, 0L), Triple(Status(State.READING, "Reading your words"), false, 0L), Triple(Status(State.UNDERSTOOD, words = w), false, 0L), Triple(Status(State.WAITING, "Starting the model", w), false, 18_000L),
            Triple(Status(State.THINKING, "Step 3", w), false, 24_000L), Triple(Status(State.ACTING, "Click the Wi-Fi toggle switch to turn it on.", w), false, 0L), Triple(Status(State.STOPPING, "Finishing the current operation", w), false, 0L), Triple(Status(State.STOPPED, "Nothing was done", w), false, 0L),
            Triple(Status(State.DONE, "Camera is open", "Open camera"), false, 0L), Triple(Status(State.FAILED, "No app called “netflix”", "Open Netflix"), false, 0L), Triple(Status(State.BLOCKED, "“Pay now” is yours to press", "Tap pay now"), false, 0L), Triple(Status(State.WAKING, "Model loading"), false, 0L), Triple(Status(State.NOT_READY, "Accessibility is off"), false, 0L), Triple(Status(State.CHECKING, "Is Camera open?", "Open camera"), false, 0L), Triple(Status(State.UNSURE, "I could not check the result. Please look.", w), false, 0L),
            Triple(Status(State.ACTING, "설정 여는 중", "설정 열어줘"), false, 0L), Triple(Status(State.FAILED, "No app called “netflix”"), true, -1L), Triple(Status(State.BLOCKED, "“Pay now” is yours to press"), true, -1L))
        for ((i, p) in shown.withIndex()) { val (s, heard, at) = p; val x = 20 + i % 2 * 350.0; val y = 20 + i / 2 * 165.0; val small = at < 0; val q = if (small) 8.0 else 12.0; val lines = wrap(if (small) s.detail else s.line(at, heard), 36); val active = !s.state.finished; val row = if (active || s.state.lingers) 56.0 else 40.0
            out.append("<rect x='${x * k}' y='${y * k}' width='${328 * k}' height='${(2 * q + row + 24 * lines.size) * k}' rx='${20 * k}' fill='black'/>").append(eyes(s.state.look, (x + q + 30) * k, (y + q + row / 2) * k, 92 * k, if (heard) 0.9f else 0.05f))
            out.append("<text x='${(x + q + 72) * k}' y='${(y + q + row / 2 + 7) * k}' font-size='${20 * k}' font-weight='600' fill='white'>${s.state.word}</text>")
            lines.forEachIndexed { n, l -> out.append("<text x='${(x + q) * k}' y='${(y + q + row + 18 + 24 * n) * k}' font-size='${18 * k}' fill='#BFBFBF'>${esc(l)}</text>") }
            if (active || s.state.lingers) out.append(stop(x + 328 - q - 80, y + q, 80.0, if (active) "Stop" else "Close", s.state == State.STOPPING)) }
        File("build/face").mkdirs(); File("build/face/panel.svg").writeText("<svg xmlns='http://www.w3.org/2000/svg' width='${720 * k}' height='${1660 * k}' font-family='Roboto, Helvetica Neue'><rect width='100%' height='100%' fill='#D8D4CC'/>$out</svg>")
        out.clear()
        fun face(x: Double, y: Double, fw: Double, fh: Double, s: Status, at: Long, heard: Boolean, button: String) { val side = fw > fh; val low = fh < 600; val m = minOf(fw, fh); val c = y + fh * (if (low) 0.33 else 0.42); var ty = c + m * (if (side) 0.30 else 0.25)
            out.append("<rect x='${x * k}' y='${y * k}' width='${fw * k}' height='${fh * k}' fill='black'/>").append(eyes(s.state.look, (x + fw / 2) * k, c * k, 1.28 * m * k, 0.9f))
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
    /** No two states may look alike in a still picture: overlap of the lit areas, 1 means the same. */
    @Test fun statesDiffer() {
        fun inside(p: FloatArray, x: Float, y: Float): Boolean { var on = false; var j = p.size - 2; for (i in p.indices step 2) { if (p[i + 1] > y != p[j + 1] > y && x < (p[j] - p[i]) * (y - p[i + 1]) / (p[j + 1] - p[i + 1]) + p[i]) on = !on; j = i }; return on }
        fun shape(l: Look): Set<Int> { val r = Run(); r.level = .3f; r.to(l, 2000); val lit = HashSet<Int>()
            for (e in r.now) { val a = EyeMotion.lids(e); val b = EyeMotion.pupil(e); val dark = EyeMotion.pupilStrength(e) > .5f; for (gy in 0 until 120) for (gx in 0 until 160) { val x = (gx - 80) / 200f; val y = (gy - 60) / 200f; if (inside(a, x, y) && !(dark && inside(b, x, y))) lit += gy * 160 + gx } }
            return lit }
        val all = Look.entries.associateWith { shape(it) }; val near = ArrayList<Pair<Float, String>>()
        for (a in Look.entries) for (b in Look.entries) if (a < b) near += all[a]!!.intersect(all[b]!!).size / all[a]!!.union(all[b]!!).size.toFloat() to "$a $b"
        near.sortByDescending { it.first }; File("build/face").mkdirs(); File("build/face/closest.txt").writeText(near.take(12).joinToString("\n")); assertTrue("${near.take(8)}", near[0].first < .75f)
    }
}
