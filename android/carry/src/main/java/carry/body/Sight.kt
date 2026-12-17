package carry.body

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/**
 * What is on screen, as boxes. Reads whether a thing has words, never the words; nothing is stored, logged or sent.
 * A full look takes tens of ms, so while a list moves only the thing Carry sits on is asked again, as fast as Android answers.
 * Works on its own thread.
 */
class Sight(private val s: AccessibilityService, private val closed: (String) -> Boolean, private val home: () -> String, private val moved: (Long, Box?, Long) -> Unit, private val out: (Scene) -> Unit) {
    private val thread = HandlerThread("carry-sight").apply { start() }; private val h = Handler(thread.looper)
    private val quick = HandlerThread("carry-follow").apply { start() }; private val f = Handler(quick.looper)
    /** The display Carry is on: its density, and which windows to read. */
    @Volatile var d = s.resources.displayMetrics.density; @Volatile var display = 0
    @Volatile private var dueAt = 0L; @Volatile private var riding = 0L; @Volatile private var movedAt = 0L; @Volatile private var followUntil = 0L; private var lookedAt = 0L; @Volatile private var urgent = false; private var restUntil = 0L; private var streak = 0
    @Volatile private var nodes: Map<Long, AccessibilityNodeInfo> = emptyMap(); @Volatile var room = Box(0f, 0f, 100f, 100f)
    @Volatile var lookMs = 0L; private set; @Volatile var rideMs = 0f; private set; @Volatile var seen = 0; private set
    @Volatile var off = false

    fun stop() { off = true; thread.quitSafely(); quick.quitSafely() }
    /** Something changed. [soon]: another window, where waiting would leave Carry on a button. */
    fun changed(soon: Boolean) { if (off) return; val now = SystemClock.uptimeMillis(); if (soon) urgent = true; val at = if (soon) now else maxOf(now + 120, restUntil)
        if (dueAt != 0L && dueAt <= at) return; dueAt = at; h.removeCallbacks(look); h.postAtTime(look, at) }
    /** Carry's own drawing and touch windows, as seen: their coming and going is no news. */
    @Volatile var mine = setOf<Int>(); private set
    /** Carry may be taken hold of and something changed: look soon, [gap] after the last time, also in an app that is made to wait. */
    fun check(gap: Long) { if (off) return; val at = maxOf(SystemClock.uptimeMillis() + 60, lastEnd + maxOf(gap, minOf(1_000, lookMs * 4))); if (dueAt != 0L && dueAt <= at) return; dueAt = at; h.removeCallbacks(look); h.postAtTime(look, at) }
    /** A finger went down somewhere, or a list says it moved. Android tells of scrolling up to 100 ms late, so the finger counts too. */
    fun touched() = follow(400)
    fun scrolled() { follow(400); changed(false) }
    fun rideOn(id: Long) { riding = id }

    private fun follow(ms: Long) { if (off || riding == 0L) return; followUntil = maxOf(followUntil, SystemClock.uptimeMillis() + ms); f.removeCallbacks(ride); f.post(ride) }
    private val ride = object : Runnable { private var last: Box? = null; private var of = 0L
        override fun run() {
            val id = riding; val n = nodes[id]; if (off || id == 0L || n == null) return
            val t0 = System.nanoTime(); val there = n.refresh() && n.isVisibleToUser; val t = System.nanoTime(); n.getBoundsInScreen(at); rideMs = (t - t0) / 1e6f
            val b = if (there) box(at) else null; val now = SystemClock.uptimeMillis()
            if (of == id && b != last) { movedAt = now; followUntil = maxOf(followUntil, now + 400) }
            last = b; of = id; moved(id, b, t)
            if (there && now < followUntil) f.postDelayed(this, if (now - movedAt < 400) 4 else 12)
        } }
    private val at = Rect(); @Volatile private var lastEnd = 0L
    private fun box(r: Rect) = Box(r.left / d, r.top / d, r.right / d, r.bottom / d)

    private val look: Runnable = Runnable { val t = SystemClock.uptimeMillis(); if (!urgent && t - movedAt < 150 && t - lookedAt < 1_200 && riding != 0L) { dueAt = t + 80; again() } else { dueAt = 0; val t = SystemClock.uptimeMillis(); if (!off) {   // a full look holds up the app, and the list with it
        urgent = false; lookedAt = t; val sc = runCatching { read() }.getOrElse { Scene("", room, secret = true) }.copy(at = t); val end = SystemClock.uptimeMillis(); lookMs = end - t; streak = if (t - maxOf(lastEnd, restUntil) < 500) streak + 1 else 0; lastEnd = end; restUntil = if (streak < 3) 0 else end + minOf(1_000, lookMs * 4)       // only an app that never stops changing has to wait
        seen = sc.things.size; out(sc) } } }
    private fun again() { h.postAtTime(look, dueAt) }
    private fun read(): Scene {
        val root = s.rootInActiveWindow ?: return Scene("", room, secret = true)                 // unreadable counts as protected
        val pkg = root.packageName?.toString().orEmpty()
        if (shut(pkg)) return Scene(pkg, room, secret = true)
        val fresh = HashMap<Long, AccessibilityNodeInfo>(); val things = ArrayList<Thing>(); var secret = false; val digits = HashSet<Char>(); var left = 2500; val r = Rect()
        val blocked = ArrayList<Box>(); val others = ArrayList<AccessibilityNodeInfo>()
        var keys: Box? = null
        for (w in s.windowsOnAllDisplays.get(display) ?: s.windows) { val own = w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY; if (own && (w.title == "Carry" || w.title == "Carry hand")) { if (w.id !in mine) mine = (mine + w.id).toList().takeLast(32).toSet(); continue }
            if (w.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) { w.getBoundsInScreen(r); if (r.height() > 40 * d) keys = box(r) }
            else if (own && (w.title == "Carry status" || w.title == "Carry caption")) { w.getBoundsInScreen(r); things += Thing(1, box(r), true, true, true) }    // its own panel: read, sat on, never covered
            // any other window, such as the second half of a split screen, a dialog's background or a call: nothing there may lose a touch, and it can hold a secret too
            else if (w.id != root.windowId) { w.getBoundsInScreen(r); blocked += box(r)
                if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) { val o = w.root; if (o == null) { if (w.layer > (root.window?.layer ?: 0)) secret = true } else if (shut(o.packageName?.toString().orEmpty())) secret = true else others += o } } }
        val rw = room
        fun walk(n: AccessibilityNodeInfo?, depth: Int, row: Boolean) {
            if (n == null || secret) return; if (depth > 60 || left-- <= 0) { secret = true; return }     // not all of it was read: there may be a password field further on
            if (!n.isVisibleToUser) return
            n.getBoundsInScreen(r); val b = box(r); val kids = n.childCount
            if (n.isPassword) { secret = true; return }
            if (b.w > 4 && b.h > 4 && b.r > rw.l && b.l < rw.r && b.b > rw.t && b.t < rw.b) {
                val huge = b.w * b.h > rw.w * rw.h * .45f; val said = n.text; val words = !said.isNullOrEmpty() || kids == 0 && b.w < 120 && b.h < 120 && n.className?.contains("Image") == true && !n.isClickable   // an icon is as bad to cover as a word
                (said ?: n.contentDescription)?.let { if (KEY.matches(it)) digits += it.first { c -> c in '0'..'9' } }
                if (huge && (n.isClickable || n.isLongClickable || kids == 0) || n.className?.let { c -> DRAWN.any { it in c } } == true) blocked += b        // a game, a video, a map: all of it may take touches
                val tap = (n.isClickable || n.isLongClickable || n.isEditable || n.isCheckable) && !huge
                // something with a top edge one can stand on: a row, a card, a button, an icon
                val edge = !huge && b.w >= 36 && b.h >= 20 && b.h < rw.h * .5f && b.t > rw.t + 24 && (tap || row)
                if (words || tap || edge || n.isScrollable) { val id = n.hashCode().toLong() * 31 + n.windowId
                    things += Thing(id, b, words, tap, edge, n.isScrollable); if (edge) fresh[id] = n }
            }
            for (i in 0 until kids) { val c = n.getChild(i); if (c == null) blocked += b else walk(c, depth + 1, n.isScrollable) }       // a part that does not answer may take touches
        }
        walk(root, 0, false); for (o in others) { left = 2500; walk(o, 0, false) }; nodes = fresh
        return Scene(pkg, rw, things, pkg == home(), keys, secret || digits.size == 10, blocked = blocked)
    }
    companion object { private val PROTECTED = listOf("permissioncontroller", "packageinstaller", "biometrics", "credentialmanager", "authfw", "samsungpass")
        /** More careful than [carry.Guard]: being absent from an app by mistake costs nothing. */
        private val MONEY = listOf("bank", "card", "pay", "wallet", "finance", "securities", "stock", "trading", "crypto", "kbstar", "shinhan", "nonghyup")
        /** A key of a number pad: "2", or "2 ABC". All ten on one screen are a PIN pad, a dialler or a calculator. */
        private val KEY = Regex("(숫자 |number |digit )?[0-9]( ?번)?([\\s,]+[A-Zㄱ-ㅎㅏ-ㅣ+, ]{1,9})?")
        /** Views that draw themselves and say nothing about touches. */
        private val DRAWN = listOf("Surface", "Texture", "GLView", "MapView", "Canvas", "PlayerView") }
    private fun shut(pkg: String) = PROTECTED.any { it in pkg } || MONEY.any { it in pkg.lowercase() } || closed(pkg)
}
