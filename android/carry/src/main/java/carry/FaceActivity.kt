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

/** Carry's face. Tap talks or stops; while asleep, tap does the one thing that is missing. Hold opens the settings. */
class FaceActivity : Activity() {
    private lateinit var face: FaceView; private lateinit var words: LinearLayout
    private lateinit var reason: TextView; private lateinit var note: TextView; private lateinit var fix: TextView; private lateinit var grey: TextView
    private val ui = Handler(Looper.getMainLooper()); private var asleep: Asleep? = null; private var waits = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK)); window.setDecorFitsSystemWindows(false)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        val d = resources.displayMetrics.density; val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        fun text(size: Float, color: Int, tap: (() -> Unit)? = null) = TextView(this).apply { textSize = size; setTextColor(color); typeface = medium; gravity = Gravity.CENTER
            if (tap != null) { minHeight = (48 * d).toInt(); setPadding((24 * d).toInt(), 0, (24 * d).toInt(), 0); setOnClickListener { tap() } } }
        reason = text(14f, GREY); note = text(14f, GREY); fix = text(14f, CYAN) { act() }
        grey = text(12f, GREY) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }.apply { text = "Switch greyed out?"
            contentDescription = "Switch greyed out? Opens App info. In its menu, choose Allow restricted settings." }
        words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; for (v in listOf(reason, note, fix, grey)) addView(v) }
        face = FaceView(this).apply {
            setOnClickListener { if (asleep == null || CarryService.busy) CarryService.toggle(this@FaceActivity) else act() }
            setOnLongClickListener { startActivity(Intent(this@FaceActivity, CarryActivity::class.java)); true }
            accessibilityDelegate = object : View.AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(v: View, i: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(v, i)
                i.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, "Settings")) } }
            placed = { y -> words.translationY = y }
        }
        setContentView(FrameLayout(this).apply { addView(face); addView(words, FrameLayout.LayoutParams(-1, -2)) })
    }
    override fun onWindowFocusChanged(on: Boolean) { super.onWindowFocusChanged(on); if (on) window.insetsController?.run { systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsets.Type.systemBars()) } }
    override fun onResume() { super.onResume(); Update.screen = this; CarryService.start(this); tick.run() }
    override fun onPause() { ui.removeCallbacks(tick); super.onPause() }
    override fun onStop() { super.onStop(); if (Update.screen === this) { Update.screen = null; Update.check(this) } }
    private val tick = object : Runnable { override fun run() {
        val a = CarryService.asleep(this@FaceActivity); asleep = a
        face.look = if (a != null) Look.ASLEEP else CarryService.look
        words.visibility = if (a != null) View.VISIBLE else View.GONE
        if (a != null) { put(reason, a.reason); put(note, if (CarryService.busy) CarryService.status else a.note); put(fix, a.fix?.label.orEmpty()); grey.visibility = if (a.fix == Fix.ACCESSIBILITY) View.VISIBLE else View.GONE }
        val say = if (a != null) "Carry is asleep. ${a.reason}" else "Carry is ${face.look.name.lowercase()}"
        if (face.contentDescription != say) face.contentDescription = say
        if (Fetch.running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (a?.fix == Fix.RETRY && ++waits % 50 == 0) CarryService.replan()   // Android does not say when memory is free again
        ui.postDelayed(this, 100)
    } }
    private fun put(v: TextView, s: String) { if (v.text.toString() != s) v.text = s; v.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE }
    private fun act() { when (asleep?.fix) {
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
    var look = Look.ASLEEP; var placed: (Float) -> Unit = {}
    private val face = Face(); private val path = Path(); private val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0000F0.toInt() }; private val cyan = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1FFAFF.toInt() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { val side = w > h; face.size(side); placed(centre() + minOf(w, h) * (if (side) 0.16f else 0.2f)) }
    private fun centre() = height * (if (width > height) 0.46f else 0.42f)
    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis(); face.reduced = !ValueAnimator.areAnimatorsEnabled(); val part = face.step(look, now); val s = minOf(width, height).toFloat()
        // the whole face moves a little every minute, so the same pixels are not lit for hours
        val m = now / 60_000; val dx = (m % 3 - 1) * 0.012f * s; val dy = (m / 3 % 3 - 1) * 0.012f * s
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
