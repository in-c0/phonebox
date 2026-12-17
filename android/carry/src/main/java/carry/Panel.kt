package carry

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Carry's status over other apps: its eyes, one word, one detail, and Stop. A window of the accessibility service, so it
 * needs no further permission. It takes no focus, is gone while the screen is photographed or touched, and never shows
 * over a window Carry cannot read or a permission or install dialog. Main thread, except [away].
 */
class Panel(private val service: AccessibilityService) {
    private val ui = Handler(Looper.getMainLooper()); private val wm = service.getSystemService(WindowManager::class.java); private val d = service.resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).toInt()
    private val prefs = service.getSharedPreferences("carry", Context.MODE_PRIVATE)
    private val eyes = SmallEyes(service).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
    private fun text(size: Float, color: Int) = TextView(service).apply { textSize = size; setTextColor(color); typeface = Typeface.create(Typeface.DEFAULT, 600, false) }
    private val word = text(20f, WHITE); private val line = text(18f, GREY_LIGHT).apply { typeface = Typeface.DEFAULT; maxLines = 4; ellipsize = TextUtils.TruncateAt.END; fontFeatureSettings = "tnum" }
    private val stop: TextView = text(16f, CYAN).apply { text = "Stop"; gravity = Gravity.CENTER; minWidth = dp(80f); minHeight = dp(56f); background = outline(d); setOnClickListener { if (CarryService.last.state.finished) box.performClick() else CarryService.stopCommand() } }
    private val head: LinearLayout = LinearLayout(service).apply { gravity = Gravity.CENTER_VERTICAL; addView(eyes, LinearLayout.LayoutParams(dp(60f), dp(40f))); addView(word, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12f); marginEnd = dp(12f) }); addView(stop, LinearLayout.LayoutParams(-2, -2)) }
    private val box: LinearLayout = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL; background = GradientDrawable().apply { setColor(BLACK); cornerRadius = 20 * d }
        addView(head, LinearLayout.LayoutParams(-1, -2)); addView(line, LinearLayout.LayoutParams(-1, -2)) }
    private val at = WindowManager.LayoutParams(0, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; title = "Carry status"; windowAnimations = 0 }
    private var shown = false; private var seen = 0L; private var covered = true; private var looking = 0L; private var small = false; private var closed = false
    @Volatile private var hiding = 0

    private val looker = Executors.newSingleThreadExecutor { Thread(it, "carry-look") }      // asks the app in front, which may take seconds to answer
    private val caption = Caption(service); private var captionUntil = 0L
    private var under = 0; private var highest = Int.MAX_VALUE; private var tall = 0     // while it makes room for the caption: the line it stays above, the highest place it has had, and the screen this is for
    init { drag() }
    fun poke() { ui.post { ui.removeCallbacks(tick); tick.run() } }
    fun close() { closed = true; ui.removeCallbacks(tick); hide(); looker.shutdown() }

    private val tick: Runnable = object : Runnable { override fun run() {
        if (closed) return
        val s = CarryService.last; val now = SystemClock.elapsedRealtime(); val over = s.over(now)
        val want = s.state != State.READY && seen != s.since && (!over || s.state.lingers)
        if (!want) { hide(); settle(); covered = true; return }                                   // nothing to say: no more ticks until the next poke
        ui.postDelayed(this, if (over) 1_000 else 100)
        if (looking == 0L) { looking = now; looker.execute { val c = runCatching { protectedWindow() }.getOrDefault(true); ui.postDelayed({ looking = 0 }, 200); ui.post { covered = c } } }
        if (hiding > 0 || covered || looking > 0 && now - looking > 1_000 || Update.screen != null) { hide(); return }
        small = over; val spoken = captions(s, now); eyes.look = s.state.look; put(word, s.state.word); put(line, if (spoken) (if (s.state.talking) "" else s.copy(words = "").line(now)) else if (small) s.detail else s.line(now, Ears.heard)); line.maxLines = if (small) 1 else 4; line.visibility = if (line.text.isEmpty()) View.GONE else View.VISIBLE
        stop.visibility = if (CarryService.busy && !s.state.finished || s.state.lingers) View.VISIBLE else View.GONE; put(stop, if (s.state.finished) "Close" else "Stop"); stop.isEnabled = s.state != State.STOPPING; stop.alpha = if (stop.isEnabled) 1f else 0.4f    // stays in its place
        val say = "Carry: ${s.state.word}. ${s.detail}"; if (box.contentDescription != say) box.contentDescription = say
        show()
    } }
    /** Dialogs that decide about safety must stay fully visible. Android hides the permission dialog's content from services like this one, so "cannot read it" counts too. */
    private fun protectedWindow(): Boolean { val p = service.rootInActiveWindow?.packageName?.toString() ?: return true; return PROTECTED.any { it in p } }
    private fun put(v: TextView, t: String) { if (v.text.toString() != t) v.text = t }
    private fun show() {
        val area = wm.currentWindowMetrics; val safe = area.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val w = minOf(dp(328f), area.bounds.width() - safe.left - safe.right - dp(24f)); val p = dp(if (small) 8f else 12f)
        if (box.paddingLeft != p) box.setPadding(p, p, p, p)
        if (tall != area.bounds.height()) { settle(); tall = area.bounds.height() }
        if (caption.top > 0) under = caption.top else if (CarryService.last.state == State.STARTING && prefs.getBoolean("captions", true)) under = caption.line()     // already makes room, so Stop does not move when the caption comes
        val end = area.bounds.height() - safe.bottom; val high = if (under == 0) 0 else { box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), 0); box.measuredHeight }
        val place = (safe.top + dp(8f) + prefs.getInt("panelY", 0)).coerceIn(safe.top, maxOf(safe.top, if (under > 0) minOf(under - dp(8f) - high, end - dp(96f)) else end - dp(96f)))     // never over the caption
        val y = if (under > 0) minOf(place, highest).also { highest = it } else place      // never down by itself: a tap on Stop would land in the app below
        if (shown && at.width == w && at.y == y) return
        at.width = w; at.y = y; at.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS; at.fitInsetsTypes = 0
        if (shown) wm.updateViewLayout(box, at) else runCatching { wm.addView(box, at); shown = true }.onFailure { Diary.add("PANEL refused: $it") }
    }
    private fun settle() { under = 0; highest = Int.MAX_VALUE }
    private fun topEdge() = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()).top + dp(8f)
    /** How far down the panel may be dragged. */
    private fun lowest(): Int { val m = wm.currentWindowMetrics; val safe = m.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); return maxOf(0, m.bounds.height() - safe.bottom - safe.top - dp(104f)) }
    /** Words go to the caption while they are being said, not to the panel as well. Returns whether the caption has them. */
    private fun captions(s: Status, now: Long): Boolean {
        val talking = s.state.talking && prefs.getBoolean("captions", true)
        if (talking) captionUntil = now + 650                                   // the last words stay this long; the command does not wait for it
        else if (now >= captionUntil || s.words.isEmpty() || s.state == State.STOPPING || s.state.finished) { caption.hide(); return false }
        return caption.show(s.words.ifEmpty { if (s.state != State.LISTENING) "Reading your words" else if (Ears.heard) "Hearing you" else "Say a command" })
    }
    private fun hide() { caption.hide(); if (shown) { shown = false; runCatching { wm.removeViewImmediate(box) } } }
    /** Up and down only. A touch that does not move dismisses a finished state. */
    private fun drag() { var y0 = 0f; var from = 0; var moved = false
        box.setOnTouchListener { v, e -> when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { y0 = e.rawY; from = (at.y - topEdge()).coerceIn(0, lowest()); moved = false }
            MotionEvent.ACTION_MOVE -> { if (abs(e.rawY - y0) > ViewConfiguration.get(service).scaledTouchSlop) moved = true; if (moved) { highest = Int.MAX_VALUE; if (caption.top == 0) under = 0; prefs.edit().putInt("panelY", (from + (e.rawY - y0).toInt()).coerceIn(0, lowest())).apply(); if (shown) show() } }
            MotionEvent.ACTION_UP -> if (!moved) v.performClick() }; true }
        box.setOnClickListener { val s = CarryService.last; if (s.state.finished) { seen = s.since; hide() } } }

    /** Runs [f] on this worker thread while no pixel of the panel is on screen. */
    fun <T> away(f: () -> T): T {
        val gone = CountDownLatch(1); var was = false
        ui.post { hiding++; was = shown; captionUntil = 0; hide(); gone.countDown() }
        try { check(gone.await(2, TimeUnit.SECONDS)) { "the phone was too busy" }; if (was) Thread.sleep(100); return f() } finally { ui.post { hiding-- } }    // 100 ms: the screen is drawn again without it
    }
    companion object {
        const val BLACK = 0xFF000000.toInt(); const val WHITE = 0xFFFFFFFF.toInt(); const val GREY_LIGHT = 0xFFBFBFBF.toInt(); const val CYAN = 0xFF1FFAFF.toInt()
        private val PROTECTED = listOf("permissioncontroller", "packageinstaller", "biometrics", "credentialmanager")
        fun outline(d: Float) = GradientDrawable().apply { setColor(BLACK); cornerRadius = 10 * d; setStroke((1.5f * d).toInt(), CYAN) }
    }
}
