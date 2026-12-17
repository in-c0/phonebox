package carry

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.*

/** Screens lower than this many dp get the tight layout: the Flip7's cover is nearly square. */
private const val LOW = 600

/** Carry's face. Tap talks or stops; while asleep, tap does the one thing that is missing. Hold opens the settings. */
class FaceActivity : Activity() {
    private lateinit var face: FaceView; private lateinit var words: LinearLayout; private lateinit var buttons: LinearLayout
    private lateinit var reason: TextView; private lateinit var note: TextView; private lateinit var fix: TextView; private lateinit var grey: TextView
    private val ui = Handler(Looper.getMainLooper()); private var asleep: Asleep? = null; private var waits = 0; private var wasLow: Boolean? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK)); window.setDecorFitsSystemWindows(false)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        val d = resources.displayMetrics.density; val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fun text(size: Float, color: Int, tap: (() -> Unit)? = null) = TextView(this).apply { textSize = size; setTextColor(color); typeface = medium; gravity = Gravity.CENTER
            if (tap != null) { minHeight = (48 * d).toInt(); setPadding((24 * d).toInt(), 0, (24 * d).toInt(), 0); setOnClickListener { tap() } } }
        val gap = (8 * d).toInt()
        reason = text(30f, Panel.WHITE); note = text(20f, Panel.GREY_LIGHT).apply { typeface = Typeface.DEFAULT; maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END; fontFeatureSettings = "tnum" }
        fix = text(16f, CYAN) { act() }.apply { minWidth = (112 * d).toInt(); minHeight = (56 * d).toInt(); background = Panel.outline(d); layoutParams = LinearLayout.LayoutParams(-2, -2) }
        grey = text(14f, GREY) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }.apply { text = "Switch greyed out?"
            contentDescription = "Switch greyed out? Opens App info. In its menu, choose Allow restricted settings." }
        words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(gap * 3, 0, gap * 3, 0); for (v in listOf(reason, note)) addView(v) }
        buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; for (v in listOf(fix, grey)) addView(v) }
        face = FaceView(this).apply {
            setOnClickListener { if (CarryService.busy) Unit else if (asleep == null) CarryService.press(this@FaceActivity) else act() }
            setOnLongClickListener { startActivity(Intent(this@FaceActivity, CarryActivity::class.java)); true }
            accessibilityDelegate = object : View.AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(v: View, i: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, i)
                i.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, "Settings")) } }
            placed = { y -> words.translationY = y }
        }
        setContentView(FrameLayout(this).apply { addView(face); addView(words, FrameLayout.LayoutParams(-1, -2)); addView(buttons, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)) })    // the button never moves with the text
    }
    override fun onWindowFocusChanged(on: Boolean) { super.onWindowFocusChanged(on); if (on) window.insetsController?.run { systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsets.Type.systemBars()) } }
    override fun onResume() { super.onResume(); Update.screen = this; CarryService.start(this); tick.run() }
    override fun onPause() { ui.removeCallbacks(tick); super.onPause() }
    override fun onStop() { super.onStop(); if (Update.screen === this) { Update.screen = null; Update.check(this) } }
    private val tick = object : Runnable { override fun run() {
        val a = CarryService.asleep(this@FaceActivity); asleep = a
        val busy = CarryService.busy || CarryService.now.state.finished   // a result is read before the reason for sleeping
        val st = if (a != null && !busy) Status(a.state()) else CarryService.now; val t = SystemClock.elapsedRealtime()
        val low = resources.configuration.screenHeightDp < LOW      // the cover screen, or on its side
        if (low != wasLow) { wasLow = low; note.textSize = if (low) 22f else 20f; note.maxLines = if (low) 2 else 4; buttons.translationY = -(if (low) 14f else 200f) * resources.displayMetrics.density }
        face.look = if (a != null && !busy) Look.ASLEEP else st.state.look
        put(reason, st.state.word); put(note, if (a != null && !busy) listOf(a.reason, a.note).filter { it.isNotEmpty() }.joinToString("\n") else st.line(t, Ears.heard).let { if (low) it.replace("\n", " · ") else it })   // run together where the screen is low, so Stop fits under it
        put(fix, if (CarryService.busy) (if (st.state.finished) "" else "Stop") else a?.fix?.label.orEmpty()); fix.isEnabled = st.state != State.STOPPING; fix.alpha = if (fix.isEnabled) 1f else 0.4f; grey.visibility = if (!busy && a?.fix == Fix.ACCESSIBILITY) View.VISIBLE else View.GONE
        val say = "Carry: ${st.state.word}. ${if (a != null && !busy) a.reason else st.detail}"; if (face.contentDescription != say) face.contentDescription = say
        if (Fetch.running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (a?.fix == Fix.RETRY && ++waits % 50 == 0) CarryService.replan()   // Android does not say when memory is free again
        ui.postDelayed(this, 100)
    } }
    private fun put(v: TextView, s: String) { if (v.text.toString() != s) v.text = s; v.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }
    private fun act() { if (CarryService.busy) CarryService.stopCommand() else when (asleep?.fix) {
        Fix.ALLOW_MIC, Fix.ALLOW_NOTES -> requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO) + if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray(), 1)
        Fix.ACCESSIBILITY -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        Fix.DOWNLOAD -> Fetch.start(this)
        Fix.WAKE -> CarryService.wake()
        Fix.RETRY -> CarryService.retry()
        null -> {}                                        // nothing to press: the text says what it is waiting for
    } }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) {
        CarryService.start(this)
        // Android stops asking after two refusals; then only App info can allow it.
        val no = p.filterIndexed { i, _ -> r[i] != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (no.isNotEmpty() && no.none { shouldShowRequestPermissionRationale(it) }) startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }
    private companion object { const val CYAN = 0xFF1FFAFF.toInt(); const val GREY = 0xFFB0B0B0.toInt() }
}

/** Draws the eyes: each one twice, first as a hard blue shadow, then in cyan. */
class FaceView(c: Context) : View(c) {
    var look = Look.ASLEEP; var mini = false; var placed: (Float) -> Unit = {}
    private val face = Face(); private val path = Path(); private val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0000F0.toInt() }; private val cyan = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1FFAFF.toInt() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { val side = w > h; face.size(side); placed(centre() + minOf(w, h) * (if (side) 0.30f else 0.25f)) }
    private fun centre() = height * (if (mini) 0.46f else if (height < LOW * resources.displayMetrics.density) 0.33f else 0.42f)
    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis(); face.reduced = !ValueAnimator.areAnimatorsEnabled(); face.level = Ears.level; val part = face.step(look, now); val s = minOf(width, height).toFloat()
        // the whole face moves a little every minute, so the same pixels are not lit for hours
        val m = now / 60_000; val k = if (mini) 0f else 0.012f * s; val dx = (m % 3 - 1) * k; val dy = (m / 3 % 3 - 1) * k
        for (left in listOf(true, false)) {
            val p = face.eyes.outline(left, part); path.rewind()
            for (i in p.indices step 2) { val x = width / 2f + dx + p[i] * s; val y = centre() + dy + p[i + 1] * s; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
            path.close(); c.save(); c.translate(face.shadowX * s, face.shadowY * s); c.drawPath(path, blue); c.restore(); c.drawPath(path, cyan)
        }
        if (face.eyes.still) postInvalidateDelayed(40) else postInvalidateOnAnimation()
    }
}

/** What the phone opens as its digital assistant (side button, corner swipe). No window of its own, so the app underneath stays the one Carry works on. */
class AssistActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val a = CarryService.asleep(this)
        if (a == null || CarryService.busy) CarryService.talk(this)
        else { if (a.fix == Fix.WAKE) CarryService.wake(); startActivity(Intent(this, FaceActivity::class.java)) }   // asleep: show why
        finish()
    }
}
