package carry.body

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.*
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.widget.FrameLayout
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Carry over other apps: one character, two windows of the accessibility service. The one it is drawn in covers the screen
 * and never takes a touch. The other is exactly as large as Carry, empty, and exists only while Carry may be grabbed.
 * Frames are drawn only while something moves. Main thread, except [away] and [hear].
 */
class Presence(private val s: AccessibilityService, private val closed: (String) -> Boolean, private val log: (String) -> Unit) {
    companion object { private const val LATE = 1_200L; private const val QUIET = 700L; private const val BUSY = 6
        @Volatile var on: Presence? = null; private set
        fun natures(c: Context): Natures { val f = File(c.filesDir, "nature.tsv"); return on?.natures ?: Natures({ if (f.exists()) f.readText() else null }, { t -> val n = File(f.path + ".new"); n.writeText(t); n.renameTo(f) }) } }
    val natures = natures(s)
    private val ui = Handler(Looper.getMainLooper()); private val prefs = s.getSharedPreferences("carry", Context.MODE_PRIVATE)
    private val mind = Mind(P(prefs.getFloat("bodyX", 200f), prefs.getFloat("bodyY", 300f)))
    private val senses = Senses(s, ui) { stir() }
    private val pace = Pace()
    private val sight: Sight = Sight(s, closed, ::homeApp, { id, b, t -> ui.post { if (stage != null && id == mind.sitsOn) { if (b == null) pace.forget() else pace.saw(id, P(b.l, b.t), t); now.moved(id, b); if (!mind.resting) stir() } } }) { sc -> ui.post { saw(sc) } }
    private var wm: WindowManager? = null; private var screen: Context? = null; private var display = -1
    private var stage: FrameLayout? = null; private var eyes: Eyes? = null; private var hand: View? = null; private var handAt: WindowManager.LayoutParams? = null
    private var ticking = false; private var lastFrame = 0L; private var hiding = 0; private var awake = true; private var d = 1f; private var pad = 0; private var left = 0; private var right = 0; private var typing = false
    private val enabled get() = prefs.getBoolean("body", true) && Build.VERSION.SDK_INT >= 33
    // measured, not guessed: shown in the report
    private var frames = 0; private var late = 0; private var costNs = 0L; private var restedMs = 0L; private var movedMs = 0L; private var stateAt = SystemClock.elapsedRealtime()

    fun start() { if (on === this) return; on = this; mind.nature = natures.now.nature
        s.registerReceiver(power, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) })
        s.getSystemService(DisplayManager::class.java).registerDisplayListener(displays, ui)
        log("BODY starts, nature ${natures.now.id} (${natures.now.why}), senses: ${senses.found}"); if (enabled) open() }
    fun stop() { if (on !== this) return; on = null; close(); sight.stop(); senses.rate(Senses.Rate.OFF); runCatching { s.unregisterReceiver(power) }; s.getSystemService(DisplayManager::class.java).unregisterDisplayListener(displays) }
    fun refresh() = ui.post { if (enabled) open() else { keep(); close(); senses.rate(Senses.Rate.OFF) } }

    /** [mind], with its clock set: no frames ran while it rested, and whatever happens now happens now. */
    private val now: Mind get() { if (sleptAt != 0L) { val t = System.nanoTime(); mind.idleFor((t - sleptAt) / 1e9f); sleptAt = t }; return mind }

    /** Its eyes are on screen now. The status panel can leave its own out. */
    val showing get() = stage != null && awake && hiding == 0 && mind.visible

    // ---- windows
    private fun lit(): Display? { val all = s.getSystemService(DisplayManager::class.java).displays; return all.firstOrNull { it.displayId == Display.DEFAULT_DISPLAY && it.state == Display.STATE_ON } ?: all.firstOrNull { it.state == Display.STATE_ON && it.flags and Display.FLAG_PRIVATE == 0 } }
    private fun open() {
        val on = lit() ?: return; if (stage != null && display == on.displayId) { measure(); return }; close()
        val c = runCatching { s.createDisplayContext(on).createWindowContext(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null) }.getOrDefault(s); screen = c; display = on.displayId
        val w = c.getSystemService(WindowManager::class.java); wm = w; d = c.resources.displayMetrics.density
        val e = Eyes(c); val f = object : FrameLayout(c) { override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && !typing) sight.touched(); return false }
            override fun onConfigurationChanged(n: android.content.res.Configuration?) { senses.ignoreAMoment(); ui.post { measure() } } }
        pad = (28 * d).toInt(); f.addView(e, FrameLayout.LayoutParams(1, 1)); f.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // told that a finger went down, not where; the touch itself goes to the app
        val at = params(-1, -1, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH).apply { title = "Carry" }
        runCatching { w.addView(f, at); stage = f; eyes = e }.onFailure { log("BODY window refused on display $display: $it"); return }
        log("BODY on display $display"); now.see(secret()); measure(); sight.changed(true); stir()
    }
    private fun params(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or flags, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.START; layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS; fitInsetsTypes = 0; windowAnimations = 0 }
    private fun close() { noHand(); stage?.let { v -> runCatching { wm?.removeViewImmediate(v) } }; stage = null; eyes = null; display = -1; ticking = false; Choreographer.getInstance().removeFrameCallback(frame); ui.removeCallbacks(later); ui.removeCallbacks(tooLate); doubtAt = 0; busy = 0; taken = null; giving = false; ui.removeCallbacks(noAnswer) }
    private fun measure() { val w = wm ?: return; val m = w.maximumWindowMetrics; val i = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemGestures()).let { g -> left = g.left; right = m.bounds.width() - g.right }
        sight.d = d; sight.display = display; sight.room = Box(i.left / d, i.top / d, (m.bounds.width() - i.right) / d, (m.bounds.height() - i.bottom) / d); senses.turned = screen?.display?.rotation ?: 0; sight.changed(true) }

    // ---- what comes in
    /** From the accessibility service. Reads the event's kind and app, not its text. */
    fun event(e: AccessibilityEvent) {
        val own = e.packageName == s.packageName      // of its own, only whole screens count: its captions and status come and go by themselves
        if (stage == null || own && (if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) e.className?.endsWith("Activity") != true else under != s.packageName)) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> { if (!touched) noHand("state-" + if (own) "own" else if (e.packageName?.toString() == under) "same" else "other"); another() }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> if (e.windowChanges and (AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or AccessibilityEvent.WINDOWS_CHANGE_FOCUSED) != 0) another() else if (e.windowId !in sight.mine) doubt("window")       // a call, a message, a floating window: it may have come under its touch window
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> sight.scrolled()
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> if (e.className?.contains("Toast") != true) { now.notice(null); stir() }
            else -> { if (e.packageName?.toString() == under) doubt("${e.className?.toString()?.substringAfterLast('.')}:${e.contentChangeTypes}:${SystemClock.uptimeMillis() - e.eventTime}") else sight.changed(false) }
        }
    }
    private fun secret() = Scene("", sight.room, secret = true)
    /** Another window is in front. It may be a secret one: without an answer in time Carry leaves, and comes back when it knows. */
    private fun another() { if (asked == 0L) ui.postDelayed(slow, 300); asked = SystemClock.uptimeMillis(); sight.changed(true) }
    /** A new button may have come under it. A look is on its way and decides; the time limit is only for when no answer comes. A window that comes and goes by the clock cannot be taken hold of. */
    private fun doubt(why: String, at: Long = SystemClock.uptimeMillis()) { if (at - newest > QUIET) busy = 0; newest = at; if (doubtAt == 0L) { by.addLast(why); if (by.size > 6) by.removeFirst(); doubtAt = at; held = hand != null; if (held) busy++; ui.postDelayed(tooLate, LATE) }
        if (hand == null) sight.changed(false) else sight.check(if (busy < BUSY) 250 else 800) }
    private val answers = ArrayDeque<String>(); private val by = ArrayDeque<String>(); private var doubtAt = 0L; private var newest = 0L; private val tooLate = Runnable { if (doubtAt != 0L && !touched) noHand("late") }
    /** Checks in a row. An app that never stops redrawing is checked less often. [worst]: the longest time, in ms, a change lay unseen under the touch window. */
    private var busy = 0; private var worst = 0L; private var held = false
    private var under = ""; private var asked = 0L; private val slow = Runnable { if (asked != 0L) hide() }
    private fun hide() { now.see(secret()); noHand("hide"); place() }
    private fun saw(sc: Scene) { if (stage == null || !awake || sc.at < asked) return; asked = 0; under = sc.app; giveBack(sc); shown = sc; if (doubtAt != 0L && sc.at >= doubtAt) { answers.addLast("${sc.at - doubtAt}+${sight.lookMs}+${SystemClock.uptimeMillis() - sc.at - sight.lookMs}"); if (answers.size > 8) answers.removeFirst(); if (held) worst = maxOf(worst, SystemClock.uptimeMillis() - doubtAt); doubtAt = 0; ui.removeCallbacks(tooLate); if (newest > sc.at) doubt("again", newest) }
        ui.removeCallbacks(slow); typing = sc.keyboard != null
        now.see(sc); sight.rideOn(mind.sitsOn); if (!mind.visible) noHand("gone") else if (mind.resting) touchable() else grip(0); if (!mind.resting) stir() else place() }
    /** Carry's other half says what it is doing, so that the eyes are true. */
    fun work(w: Work) { if (w != mind.work) ui.post { now.work = w; stir() } }
    /** A word about Carry itself. Returns the answer, or null when it was not about Carry. Any thread. */
    fun hear(text: String): String? {
        if (Regex("^(let'?s play|play with me|놀자|같이 놀자)[.!]?$", RegexOption.IGNORE_CASE).matches(text.trim())) { if (!enabled) return "Say “come back” first"; ui.post { now.play(60f); stir() }; return "You can grab me for a minute" }
        when (Words.place(text)) {
            Words.Place.AWAY -> { prefs.edit().putBoolean("body", false).apply(); refresh(); return "I'll stay away. Say “come back” when you want me" }
            Words.Place.BACK -> { if (enabled) return "I'm here"; prefs.edit().putBoolean("body", true).apply(); refresh(); return "Here I am" }
            Words.Place.ASIDE -> { if (!enabled) return "I'm away already"; ui.post { now.aside(); stir() }; return "Looking for another spot" }
            null -> {} }
        val v = when (val h = Words.hear(text, natures.now.nature, SystemClock.elapsedRealtime() - changedAt < 120_000) ?: return null) {
            is Words.Heard.Change -> natures.propose(h.set, h.say); Words.Heard.Undo -> natures.revert(); Words.Heard.Birth -> natures.to(natures.history.first()) }
        val said = when (v) { is Verdict.Accepted -> { use(); changedAt = SystemClock.elapsedRealtime(); log("NATURE ${v.v.id} from ${v.v.parent}: ${v.v.why}"); if (Words.hear(text, natures.now.nature) is Words.Heard.Change) v.v.why else "Back to: ${v.v.why}" }
            is Verdict.Refused -> { log("NATURE refused: ${v.why}"); "I kept it as it was: ${v.why}" } }
        return if (v !is Verdict.Accepted) said else when (mind.roomFor(v.v.nature)) { -1 -> "$said. There is no room for me on this screen, I will be back on the next one"; 0 -> said; else -> "$said. This screen is full, so here I sit closer or get smaller" }
    }
    @Volatile private var changedAt = -1_000_000L
    /** For measuring: sends it near [x], [y] in dp. */
    fun go(x: Float, y: Float) { ui.post { now.goTo(P(x, y)); stir() } }
    /** After any change of the nature, from here or from the settings. Takes effect on the next frame. */
    fun use() { ui.post { mind.nature = natures.now.nature; size(); stir() } }

    private val power = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { awake = i.action != Intent.ACTION_SCREEN_OFF
        if (awake) { if (enabled) open(); sight.changed(true); stir() } else { report("screen off"); hide(); senses.rate(Senses.Rate.OFF); keep(); halt() } } }       // hidden until the next look: what comes up may be the lock screen
    private val displays = object : DisplayManager.DisplayListener { override fun onDisplayAdded(i: Int) = moved(); override fun onDisplayRemoved(i: Int) = moved(); override fun onDisplayChanged(i: Int) = moved()
        private fun moved() { val l = lit() ?: return; if (enabled && l.displayId != display) { log("BODY moves to display ${l.displayId}"); senses.ignoreAMoment(); open() } else if (stage != null && senses.turned != l.rotation) measure() } }

    // ---- time
    private fun stir() { if (stage == null || !awake || hiding > 0) return; ui.removeCallbacks(later); if (!ticking) { count(false); ticking = true; lastFrame = 0; senses.rate(Senses.Rate.AWAKE); Choreographer.getInstance().postFrameCallback(frame) } }
    private fun halt() { if (ticking) { count(true); ticking = false; Choreographer.getInstance().removeFrameCallback(frame) } }
    private fun count(moved: Boolean) { val now = SystemClock.elapsedRealtime(); if (moved) movedMs += now - stateAt else restedMs += now - stateAt; stateAt = now }
    private val later = Runnable { slept = true; stir() }; private var slept = false; private var sleptAt = 0L
    private val frame = object : Choreographer.FrameCallback { override fun doFrame(t: Long) {
        if (!ticking) return; val t0 = System.nanoTime()
        // after a rest the missing time counts for its plans, not for the physics
        if (sleptAt != 0L) { mind.idleFor((t - sleptAt) / 1e9f); sleptAt = 0 }
        val dt = if (lastFrame == 0L) 1 / 120f else (t - lastFrame) / 1e9f; val due = (screen?.display?.refreshRate ?: 60f).let { 1f / it }
        if (lastFrame != 0L) { frames++; if (dt > due * 1.5f) late++ }; lastFrame = t
        mind.reduced = !ValueAnimator.areAnimatorsEnabled(); mind.ahead = pace.since(t); mind.step(dt, senses.feel); sight.rideOn(mind.sitsOn); place(); costNs += System.nanoTime() - t0
        if (mind.resting) { halt(); sleptAt = t; senses.rate(if (mind.visible && !senses.covered) Senses.Rate.REST else Senses.Rate.OFF); touchable(); ui.postDelayed(later, (mind.nextWake() * 1000).toLong()) } else { grip(t); Choreographer.getInstance().postFrameCallback(this) }
    } }
    private fun size() { val e = eyes ?: return; e.wide = mind.size.x; val w = ceil(mind.size.x * d).toInt() + 2 * pad; val h = ceil(mind.size.y * d).toInt() + 2 * pad
        if (e.layoutParams.width != w || e.layoutParams.height != h) e.layoutParams = FrameLayout.LayoutParams(w, h) }
    private fun place() { val e = eyes ?: return; size(); val show = mind.visible && hiding == 0; e.visibility = if (show) View.VISIBLE else View.INVISIBLE; if (!show) return
        val p = mind.posture(senses.feel); val at = mind.flesh.at; val w = e.layoutParams.width; val h = e.layoutParams.height
        e.translationX = at.x * d - w / 2f; e.translationY = at.y * d - h / 2f; e.pivotX = w / 2f; e.pivotY = h / 2f + mind.size.y * d / 2; e.rotation = p.lean; e.show(p) }

    // ---- being grabbed
    private var touched = false             // a finger is on it: its window must stay, or Android ends the touch
    private fun touchable() { if (touched || giving) return; val t = SystemClock.uptimeMillis(); if (hand == null && doubtAt != 0L && t - doubtAt > LATE) return
        if (!(mind.mayTouch && hiding == 0 && awake)) { if (mind.doing != Doing.HELD) noHand("not-here"); return }
        if (mind.doing == Doing.HELD) return; val w = wm ?: return; val b = mind.box
        // the strips at the sides belong to the back gesture
        val x = maxOf((b.l * d).toInt(), left); val wide = minOf((b.r * d).toInt(), right) - x; val y = (b.t * d).toInt(); if (hand != null && near(x, y)) { grab?.agreed = shown; return }; noHand("moved"); if (wide < 24 * d) return
        val g = Grab(); val v = View(screen ?: return).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; setOnTouchListener(g) }
        val at = params(wide, (b.h * d).toInt(), WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL).apply { this.x = x; this.y = y; title = "Carry hand" }
        runCatching { w.addView(v, at); hand = v; handAt = at; grab = g; hands++ } }
    private fun near(x: Int, y: Int) = handAt?.let { abs(it.x - x) <= 6 * d && abs(it.y - y) <= 6 * d } == true
    private var shown = Scene("", Box(0f, 0f, 0f, 0f), secret = true); private var taken: Pair<P, Scene>? = null; private var takenAt = 0L; private var giving = false; private var given = 0
    private var leftover = 0
    private fun tapped(at: P, before: Scene, e: MotionEvent) { if (e.eventTime - e.downTime >= 500) return; taken = at to before; takenAt = SystemClock.uptimeMillis(); sight.changed(true); ui.removeCallbacks(noAnswer); ui.postDelayed(noAnswer, 600) }
    /** No look came back in time. Android has said that something changed there, and nothing took touches there before: the tap goes to the app. Not when another window came to the front: it may be protected. */
    private val noAnswer = Runnable { val (p, before) = taken ?: return@Runnable; taken = null; if (doubtAt != 0L && asked == 0L && !before.secret && !Keepout.takes(p, before)) { blind++; deliver(p) } }; private var blind = 0
    /** The owner tapped, and Carry's window got it. If a button had just come under Carry, the tap was meant for the button: it goes there, once, and only while it is fresh. */
    private fun giveBack(now: Scene) { val (p, before) = taken ?: return; if (now.at < takenAt) return; taken = null
        if (hiding > 0 || touched || SystemClock.uptimeMillis() - takenAt > 700 || !Keepout.owed(p, before, now)) return
        deliver(p) }
    private fun deliver(p: P) { if (giving || touched || hiding > 0) return; giving = true; noHand("given"); val done = Runnable { giving = false; sight.changed(true) }
        ui.postDelayed({ if (hiding > 0 || stage == null || SystemClock.uptimeMillis() - takenAt > 800) done.run() else { given++; val path = Path().apply { moveTo(p.x * d, p.y * d) }
            val g = GestureDescription.Builder().setDisplayId(display).addStroke(GestureDescription.StrokeDescription(path, 0, 40)).build()
            if (!runCatching { s.dispatchGesture(g, null, null) }.getOrDefault(false)) given--; ui.postDelayed(done, 150) } }, 40) }       // 40 ms: until Android's touch map knows that the window is gone
    /** While it moves: the window goes as soon as it is in the wrong place, and comes back at most three times a second. */
    private fun grip(t: Long) { if (touched) return; val b = mind.box; if (!mind.mayTouch || hand != null && !near(maxOf((b.l * d).toInt(), left), (b.t * d).toInt())) noHand("moving")
        else if (hand == null && t - tried > 300_000_000L) { tried = t; touchable() } }
    private val lost = ArrayDeque<String>(); private var grab: Grab? = null; private var tried = 0L; private var downs = 0; private var grabs = 0; private var cancels = 0; private var cut = 0; private var hands = 0
    /** Takes the window away. Android then ends the touch without a word, so a hold ends here too. */
    private fun noHand(why: String = "end") { if (hand != null) { lost.addLast("$why@${SystemClock.uptimeMillis()}"); if (lost.size > 6) lost.removeFirst() }; val held = touched; touched = false; if (held) cut++; val v = hand; val at = handAt; hand = null; handAt = null
        // Android may already have sent a touch to this window. So it first stops taking new ones and goes a moment later; what still arrives is given back. Not on a screen that may be protected.
        if (v != null) { val m = wm; if (at == null || why == "end" || why == "hide" || why == "gone" || why == "given" || !runCatching { at.flags = at.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE; m?.updateViewLayout(v, at) }.isSuccess) runCatching { m?.removeViewImmediate(v) }
            else ui.postDelayed({ runCatching { m?.removeViewImmediate(v) } }, 300) }
        if (held && mind.doing == Doing.HELD) { mind.release(P()); stir() } }
    private inner class Grab : View.OnTouchListener { private var v: VelocityTracker? = null; private var from = P(); private var off = P(); private var moved = false; private var before = shown
        /** What was on screen when this touch window was last found to be in nobody's way. Each has its own: an old one can still get a tap when the next is in place. */
        var agreed = shown
        override fun onTouch(view: View, e: MotionEvent): Boolean {
            val at = P(e.rawX / d, e.rawY / d); val m = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downs++; taken = null; before = agreed; if (view !== hand) { from = at; moved = false; leftover++; m.recycle(); return true }; v = VelocityTracker.obtain(); touched = true; from = at; off = mind.flesh.at - at; moved = false; now.attend(at, .6f) }
                MotionEvent.ACTION_MOVE -> if (view !== hand) { if ((at - from).len * d > ViewConfiguration.get(s).scaledTouchSlop) moved = true } else { if (!moved && (at - from).len * d > ViewConfiguration.get(s).scaledTouchSlop) { moved = true; grabs++; mind.grab(at + off) }; if (moved) mind.drag(at + off) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (view !== hand) { if (!moved && e.actionMasked == MotionEvent.ACTION_UP) tapped(from, before, e); v?.recycle(); v = null } else { if (e.actionMasked == MotionEvent.ACTION_CANCEL) cancels++
                    // a flick so quick, or a phone so busy, that nothing came between down and up
                    else if (!moved && (at - from).len * d > ViewConfiguration.get(s).scaledTouchSlop) { moved = true; grabs++; mind.grab(at + off) }
                    v?.addMovement(m); v?.computeCurrentVelocity(1000); if (!moved && e.actionMasked == MotionEvent.ACTION_UP) tapped(from, before, e); if (moved) mind.release(P((v?.xVelocity ?: 0f) / d, (v?.yVelocity ?: 0f) / d)); v?.recycle(); v = null; touched = false; ui.post { noHand() } }
            }
            v?.addMovement(m); m.recycle(); stir(); return true } }

    /** Runs [f] on a worker thread while no pixel of Carry is on screen: for the picture the model sees, and for touches. */
    fun <T> away(f: () -> T): T { val gone = CountDownLatch(1); var was = false
        ui.post { hiding++; val e = eyes; was = e != null && e.visibility == View.VISIBLE; halt(); noHand()
            if (e == null || !was) gone.countDown() else { e.visibility = View.INVISIBLE; e.viewTreeObserver.registerFrameCommitCallback { gone.countDown() }; stage?.invalidate() } }       // counted when the frame without it is out
        try { check(gone.await(2, TimeUnit.SECONDS)) { "the phone was too busy" }; if (was) Thread.sleep(50); return f() } finally { ui.post { hiding--; stir() } } }

    private fun keep() { val p = mind.flesh.at; prefs.edit().putFloat("bodyX", p.x).putFloat("bodyY", p.y).apply() }
    private fun report(why: String) { if (frames == 0) return; count(ticking)
        log("BODY $why: moved ${movedMs / 1000} s, rested ${restedMs / 1000} s, $frames frames, $late late, ${"%.2f".format(costNs / 1e6 / frames)} ms each; last look ${sight.lookMs} ms, ${sight.seen} things, following ${"%.1f".format(sight.rideMs)} ms")
        frames = 0; late = 0; costNs = 0; movedMs = 0; restedMs = 0 }
    private fun homeApp() = s.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName.orEmpty()
    /** For measuring: where it is, and whether a finger could take hold of it now. */
    val box get() = mind.box; val holdable get() = hand != null && mind.resting
    fun dump() = "doing=${mind.doing} at=${mind.flesh.at.x.toInt()},${mind.flesh.at.y.toInt()} on=${mind.sitsOn} visible=${mind.visible} hand=${hand != null} ticking=$ticking touch=$downs/$grabs/$cancels/$cut/$hands given=$given/$leftover/$blind lost=${lost.joinToString(",")} answers=${answers.joinToString(",")} by=${by.joinToString(",")} worst=$worst up=${SystemClock.uptimeMillis()} display=$display feel=${senses.feel} light=${senses.light} hinge=${senses.hinge} nature=${natures.now.id} ${natures.now.nature.changes()} frames=$frames late=$late cost_ms=${"%.2f".format(costNs / 1e6 / maxOf(1, frames))} look_ms=${sight.lookMs} ride_ms=${sight.rideMs} things=${sight.seen}"
}
