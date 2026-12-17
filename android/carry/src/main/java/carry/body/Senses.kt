package carry.body

import android.content.Context
import android.hardware.*
import android.os.Handler
import android.view.Surface
import kotlin.math.*

/** The phone's own sense of movement. Fast while Carry moves, slow while it rests, off with the screen. */
class Senses(c: Context, private val ui: Handler, private val stirred: () -> Unit) : SensorEventListener {
    enum class Rate(val us: Int) { OFF(0), REST(100_000), AWAKE(16_000) }
    private val sm = c.getSystemService(SensorManager::class.java)
    private fun s(t: Int) = sm.getDefaultSensor(t)
    private val parts = listOfNotNull(s(Sensor.TYPE_GRAVITY), s(Sensor.TYPE_LINEAR_ACCELERATION))
    private val slow = listOfNotNull(s(Sensor.TYPE_LIGHT), s(Sensor.TYPE_PROXIMITY), s(Sensor.TYPE_HINGE_ANGLE))
    val found: String get() = (parts + slow).joinToString { it.stringType.substringAfterLast('.') }
    var turned = Surface.ROTATION_0; set(v) { if (v != field) { field = v; usual = null; calmUntil = last + 600_000_000L } }
    var feel = Feel(); private set
    var light = -1f; private set; var covered = false; private set; var hinge = -1f; private set
    private var rate = Rate.OFF; private var usual: P? = null; private var last = 0L; private var calmUntil = 0L; private var down = P(0f, 9.81f); private var shake = P()

    fun rate(r: Rate) { if (r == rate) return; rate = r; sm.unregisterListener(this); shake = P()
        if (r == Rate.OFF) return
        for (p in parts) sm.registerListener(this, p, r.us, ui); for (p in slow) sm.registerListener(this, p, 200_000, ui) }
    /** The phone was folded, or turned into another layout: that is not being thrown. */
    fun ignoreAMoment() { calmUntil = last + 600_000_000L; usual = null }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_LIGHT -> { light = e.values[0]; return }
            Sensor.TYPE_PROXIMITY -> { covered = e.values[0] < minOf(5f, e.sensor.maximumRange); return }
            Sensor.TYPE_HINGE_ANGLE -> { if (hinge >= 0 && abs(hinge - e.values[0]) > 4f) ignoreAMoment(); hinge = e.values[0]; return }
        }
        val x = e.values[0]; val y = e.values[1]; if (!x.isFinite() || !y.isFinite()) return
        val (sx, sy) = onScreen(x, y, turned)
        if (e.sensor.type == Sensor.TYPE_GRAVITY) {
            val dt = if (last == 0L) 0f else ((e.timestamp - last) / 1e9f).coerceIn(0f, .5f); last = e.timestamp
            down += (P(-sx, sy) - down) * (1 - exp(-dt / .12f))                       // the sensor reports the push of the hand, gravity is the other way
            val u = usual ?: down.also { usual = it }; usual = u + (down - u) * (1 - exp(-dt / 25f))   // how it is usually held, e.g. lying in bed
        } else shake += (P(sx, -sy) - shake) * .6f
        val calm = last < calmUntil; val was = feel
        feel = Feel(if (calm) P() else down - (usual ?: down), if (calm) P() else shake, down)
        if (rate == Rate.REST && (feel.shake.len > 5f || (feel.tilt - was.tilt).len > .35f || abs(feel.tilt.x) > 4.1f && abs(was.tilt.x) <= 4.1f)) stirred()
    }
    companion object { /** Device axes to what is right and up on the display as it is turned now. */
        fun onScreen(x: Float, y: Float, r: Int) = when (r) { Surface.ROTATION_90 -> P(-y, x); Surface.ROTATION_180 -> P(-x, -y); Surface.ROTATION_270 -> P(y, -x); else -> P(x, y) } }
}
