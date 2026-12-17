package carry

import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.graphics.Path
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView

/**
 * For measuring, in debug builds only: an empty screen on which a button appears right under Carry, again and again. A tap follows a moment later.
 * Counts what the button got. Every tap must arrive (C06: no touch lost), whether Carry was quick enough to leave or had to give it back.
 */
class Probe : Activity() {
    private val ui = Handler(Looper.getMainLooper()); private lateinit var all: FrameLayout
    private var round = 0; private var hits = 0; private val missed = ArrayList<String>(); private var waited = 0
    override fun onCreate(b: Bundle?) { super.onCreate(b); all = FrameLayout(this); setContentView(all)
        // an empty screen looks like a game, where Carry never takes a touch: so a little text, as in any app
        all.addView(TextView(this).apply { text = "Measuring touches" }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        ui.postDelayed({ next() }, 3_000) }
    override fun onDestroy() { super.onDestroy(); ui.removeCallbacksAndMessages(null) }
    private fun next() {
        val body = carry.body.Presence.on; val hands = Hands.on
        if (round == ROUNDS || waited > 60) { Log.i("CarryProbe", "rounds=$round hits=$hits missed=${missed.joinToString(",")} ${body?.dump()}"); return }
        if (body == null || hands == null || !body.holdable) { waited++; ui.postDelayed({ next() }, 500); return }
        val d = resources.displayMetrics.density; val c = body.box.centre; val after = round * 600L / (ROUNDS - 1); var got = 0; waited = 0; round++
        val at = IntArray(2).also { all.getLocationOnScreen(it) }; val w = (120 * d).toInt(); val h = (56 * d).toInt()
        val button = Button(this).apply { text = "$round"; setOnClickListener { got++ } }
        all.addView(button, FrameLayout.LayoutParams(w, h).apply { leftMargin = (c.x * d - at[0]).toInt() - w / 2; topMargin = (c.y * d - at[1]).toInt() - h / 2 })
        ui.postDelayed({ hands.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(c.x * d, c.y * d) }, 0, 50)).build(), null, null) }, after)
        // exactly one: none is a lost tap, two is a tap given back that had already arrived
        ui.postDelayed({ if (got == 1) hits++ else missed += "${after}ms:$got"; all.removeView(button); ui.postDelayed({ next() }, 1_500) }, after + 2_000)
    }
    private companion object { const val ROUNDS = 20 }
}
