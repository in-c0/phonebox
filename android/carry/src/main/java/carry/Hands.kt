package carry

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Reads the screen layout and touches it. Does nothing unless a command is running. */
class Hands : AccessibilityService() {
    companion object { @Volatile var on: Hands? = null; private set }
    @Volatile private var lastChange = 0L
    private val button = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(c: AccessibilityButtonController) { CarryService.press(this@Hands) }
    }
    private var body: carry.body.Presence? = null
    @Volatile var panel: Panel? = null; private set
    override fun onServiceConnected() { on = this; panel = Panel(this); if (body == null) body = carry.body.Presence(this, { Guard.app(it) != null }, { Diary.add(it) }).also { it.start() }; accessibilityButtonController.registerAccessibilityButtonCallback(button)
        runCatching { CarryService.start(this) } }      // Android restarts this service by itself after an update or a reboot; bring the rest back with it
    override fun onUnbind(i: Intent?): Boolean { on = null; panel?.close(); panel = null; return super.onUnbind(i) }
    override fun onDestroy() { on = null; body?.stop(); body = null; super.onDestroy() }
    override fun onInterrupt() {}
    override fun onAccessibilityEvent(e: AccessibilityEvent?) { if (e == null) return; if (e.packageName != packageName && e.eventType != AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) lastChange = System.nanoTime(); body?.event(e) }   // the panel counts seconds; that is not the app still moving
    /** Volume down stops a running command; otherwise it is just volume down. */
    override fun onKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN || !CarryService.busy) return false
        if (e.action == KeyEvent.ACTION_DOWN) CarryService.stopCommand()
        return true
    }

    val pkg: String get() = rootInActiveWindow?.packageName?.toString().orEmpty()
    /** Waits until the screen has been still for [quiet] ms, at most [max] ms. */
    fun settle(quiet: Long = 250, max: Long = 1500) {
        val t0 = System.nanoTime(); Thread.sleep(60)
        while ((System.nanoTime() - lastChange) / 1_000_000 < quiet && (System.nanoTime() - t0) / 1_000_000 < max) Thread.sleep(20)
    }

    // ---- by name
    private fun walk(n: AccessibilityNodeInfo?, depth: Int = 0, f: (AccessibilityNodeInfo) -> Unit) {
        if (n == null || depth > 60 || !n.isVisibleToUser) return
        f(n); for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1, f)
    }
    private fun own(n: AccessibilityNodeInfo) = listOfNotNull(n.text, n.contentDescription, n.hintText).joinToString(" ").trim()
    /** Everything written in and under a control, so "Send" is seen whether the icon or its parent is the button. */
    private fun label(n: AccessibilityNodeInfo): String { val s = StringBuilder(); walk(n) { s.append(own(it)).append(' ') }; return s.toString().trim() }
    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? { var p: AccessibilityNodeInfo? = n; while (p != null && !p.isClickable) p = p.parent; return p }

    /** Error text, or null when tapped. Only an exact or single partial match is tapped. */
    fun tapNamed(name: String): String? {
        val key = Reflex.key(name); val exact = ArrayList<AccessibilityNodeInfo>(); val part = ArrayList<AccessibilityNodeInfo>()
        walk(rootInActiveWindow) { n -> for (t in listOfNotNull(n.text, n.contentDescription)) { val k = Reflex.key(t.toString()); if (k == key) exact += n else if (k.contains(key)) part += n } }
        val hits = (exact.ifEmpty { part }).mapNotNull { clickable(it) }.distinct()
        if (hits.isEmpty()) return NOT_FOUND
        if (hits.size > 1) return AMBIGUOUS
        val t = hits[0]
        Guard.tap(label(t), pkg)?.let { return it }
        return if (t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) null else "the button did not respond"
    }
    fun type(text: String, replace: Boolean = false): String? {
        val f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return "no text field is selected"
        Guard.type(f.isPassword, pkg)?.let { return it }
        val before = if (replace || f.isShowingHintText) "" else f.text?.toString().orEmpty()
        val ok = f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, before + text) })
        return if (ok) null else "this field does not accept text"
    }
    fun enter(): String? {
        Guard.enter(pkg)?.let { return it }
        val f = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return "no text field is selected"
        return if (f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) null else "Enter did not work here"
    }
    fun global(what: String): String? {
        val a = when (what) { "home" -> GLOBAL_ACTION_HOME; "back" -> GLOBAL_ACTION_BACK; "recents" -> GLOBAL_ACTION_RECENTS; else -> GLOBAL_ACTION_NOTIFICATIONS }
        return if (performGlobalAction(a)) null else "the phone refused"
    }
    fun open(app: App): String? {
        val i = packageManager.getLaunchIntentForPackage(app.pkg) ?: return "${app.label} cannot be opened"
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)); return null
    }

    /** Waits a moment for [pkg] to be the app in front. */
    fun reaches(pkg: String): Boolean { repeat(15) { if (this.pkg == pkg) return true; Thread.sleep(100) }; return false }

    // ---- by place (model actions; x and y in 0..1000 of the screen)
    private fun screen(): Rect = getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
    fun labelAt(x: Int, y: Int): String {
        val s = screen(); val px = x * s.width() / 1000; val py = y * s.height() / 1000
        var best: AccessibilityNodeInfo? = null; var area = Long.MAX_VALUE; val r = Rect()
        walk(rootInActiveWindow) { n -> if (n.isClickable || own(n).isNotEmpty()) { n.getBoundsInScreen(r); val a = r.width().toLong() * r.height(); if (r.contains(px, py) && a <= area) { area = a; best = n } } }
        val b = best ?: return ""
        val c = clickable(b); if (c == null) return own(b)
        c.getBoundsInScreen(r)
        // a clickable page-sized container is not "the button"; its text would block everything on the page
        return if (r.width().toLong() * r.height() > s.width().toLong() * s.height() / 3) own(b) else label(c)
    }
    fun touch(x: Int, y: Int, holdMs: Long = 50, times: Int = 1): String? {
        val s = screen(); val p = Path().apply { moveTo(x * s.width() / 1000f, y * s.height() / 1000f) }
        val g = GestureDescription.Builder(); repeat(times) { g.addStroke(GestureDescription.StrokeDescription(p, it * 150L, holdMs)) }
        return send(g.build())
    }
    fun drag(x: Int, y: Int, x2: Int, y2: Int, ms: Long = 400): String? {
        val s = screen(); val kx = s.width() / 1000f; val ky = s.height() / 1000f
        return send(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x * kx, y * ky); lineTo(x2 * kx, y2 * ky) }, 0, ms)).build())
    }
    /** Same mapping as the Sico-GUI harness. */
    fun scroll(dir: String) = when (dir) { "up" -> drag(500, 400, 500, 800); "left" -> drag(500, 500, 300, 500); "right" -> drag(500, 500, 700, 500); else -> drag(500, 700, 500, 300) }
    private fun send(g: GestureDescription): String? = away { sendNow(g) }
    /** Runs [f] with nothing of Carry on screen: neither in the picture the model sees nor under its own finger. */
    private fun <T> away(f: () -> T): T = once(panel?.let { p -> { g -> p.away(g) } }, body?.let { b -> { g -> b.away(g) } }, f)
    private fun sendNow(g: GestureDescription): String? {
        val done = CountDownLatch(1); var ok = false
        val sent = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { ok = true; done.countDown() }
            override fun onCancelled(d: GestureDescription?) { done.countDown() }
        }, null)
        return if (sent && done.await(3, TimeUnit.SECONDS) && ok) null else "the touch did not go through"
    }

    class Shot(val rgb: ByteArray, val w: Int, val h: Int)
    /** The screen, shrunk before it reaches the model. Null when the app forbids screenshots. Never written to disk. */
    fun shot(maxPixels: Int): Shot? = away { photo(maxPixels) }
    private fun photo(maxPixels: Int): Shot? {
        var bmp: Bitmap? = null
        repeat(3) { if (bmp == null) { val l = CountDownLatch(1); var early = false
            takeScreenshot(Display.DEFAULT_DISPLAY, { it.run() }, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) { r.hardwareBuffer.use { b -> bmp = Bitmap.wrapHardwareBuffer(b, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false) }; l.countDown() }
                override fun onFailure(code: Int) { early = code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT; l.countDown() }
            })
            l.await(2, TimeUnit.SECONDS); if (early) Thread.sleep(200) } }
        val full = bmp ?: return null
        val k = minOf(1.0, kotlin.math.sqrt(maxPixels.toDouble() / (full.width.toLong() * full.height)))
        val w = maxOf(32, (full.width * k / 32).toInt() * 32); val h = maxOf(32, (full.height * k / 32).toInt() * 32)
        val small = Bitmap.createScaledBitmap(full, w, h, true); val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
        val rgb = ByteArray(w * h * 3); var o = 0
        for (p in px) { rgb[o++] = (p shr 16).toByte(); rgb[o++] = (p shr 8).toByte(); rgb[o++] = p.toByte() }
        return Shot(rgb, w, h)
    }
}
/** Runs [f] exactly once, inside [a] and [b] where there are any. Null is an ordinary answer here: for a touch it means success. */
internal fun <T> once(a: ((() -> T) -> T)?, b: ((() -> T) -> T)?, f: () -> T): T { val g = { if (b == null) f() else b(f) }; return if (a == null) g() else a(g) }
const val NOT_FOUND = "not on this screen"
const val AMBIGUOUS = "more than one match on this screen"
