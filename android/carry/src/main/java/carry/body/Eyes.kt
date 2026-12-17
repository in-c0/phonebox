package carry.body

import android.content.Context
import android.graphics.*
import android.view.View

/**
 * The owner-approved eyes (assets/eyes.frag, PR #35), drawn over other apps. The shape maths is that file's, line by line;
 * added are only transparency around it and the thin dark rim that keeps it visible on white (design/CARRY-BODY.md).
 * Knows nothing of apps, notifications or moods: it gets a [Posture] and draws it. Android 13 and later.
 */
@android.annotation.TargetApi(33) class Eyes(c: Context) : View(c) {
    private val shader = RuntimeShader(SOURCE); private val paint = Paint().apply { shader = this@Eyes.shader }
    private val d = resources.displayMetrics.density; private val l = FloatArray(12); private val r = FloatArray(12)
    var wide = 64f                                                      // dp, both eyes with rim
    /** Hides everything beyond an edge of the screen or of a thing Carry peeks from, in px of this view. Null: nothing is hidden. */
    var cut: RectF? = null
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; isForceDarkAllowed = false; setWillNotDraw(false) }

    fun show(p: Posture) { one(l, -1f, p.lidL, p, p.squash); one(r, 1f, p.lidR, p, p.squashR); invalidate() }
    private fun one(o: FloatArray, side: Float, lid: Float, p: Posture, squash: P) {
        val open = lid.coerceIn(0f, 1.1f); fun mix(a: Float, b: Float) = a + (b - a) * open
        // closed and open are EyeMotion's approved ASLEEP and READY poses; everything between is their mixture
        val unit = wide / SPAN; val tail = if (side > 0) p.lag else P()
        o[0] = side * .155f + tail.x / unit; o[1] = -tail.y / unit - (1f - squash.y) * .132f * .72f;        // pressed against what it stands on, not shrunk in the air
        o[2] = .116f * squash.x; o[3] = .132f * squash.y
        o[4] = (mix(0f, -side * .12f * (1 - minOf(1f, p.gaze.len * 2))) + p.gaze.x * .42f * open); o[5] = mix(0f, .12f * (1 - minOf(1f, p.gaze.len * 2))) - p.gaze.y * .36f * open
        o[6] = -side * .06f; o[7] = mix(.035f, 1f); o[8] = mix(.0252f, .72f); o[9] = mix(-.22f, 0f); o[10] = 0f; o[11] = open
    }
    override fun onDraw(c: Canvas) {
        val unit = wide / SPAN * d
        shader.setFloatUniform("uOrigin", width / 2f, height / 2f)
        shader.setFloatUniform("uScale", unit)
        shader.setFloatUniform("uL", l); shader.setFloatUniform("uR", r); shader.setFloatUniform("uRim", .85f * d / unit, 1.25f * d / unit)
        cut?.let { c.clipRect(it) }; c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
    companion object {
        /** Width of the approved pair with its rim, in the shader's own units. */ const val SPAN = .565f
        private const val SOURCE = """
uniform float2 uOrigin; uniform float uScale; uniform float uL[12]; uniform float uR[12]; uniform float2 uRim;
float fill(float d, float aa) { return 1.0 - smoothstep(-aa, aa, d); }
// x: distance to the eye's outline, y: to the pupil's. grow: the same eye, larger by that much on every side.
float2 eye(float2 uv, float2 c, float2 size, float2 gaze, float tilt, float up, float lo, float curve, float grow) {
    float2 q = uv - c; float cs = cos(tilt), sn = sin(tilt); float2 p = float2(cs*q.x + sn*q.y, -sn*q.x + cs*q.y);
    float2 s = size + grow; p /= s;
    up = (up*size.y + grow)/s.y; lo = (lo*size.y + grow)/s.y; curve *= size.y/s.y;
    float m = max(0.0, 1.0 - p.x*p.x); float arch = sqrt(m); float spine = curve*m;
    float upper = spine + arch*up*(1.0 - 0.15*p.x); float lower = spine - arch*lo;
    float k = min(s.x, s.y);
    return float2(max(max(p.y - upper, lower - p.y), abs(p.x) - 1.0)*k, (length((p - gaze)/float2(0.25, 0.43)) - 1.0)*k*0.25);
}
half4 main(float2 xy) {
    float2 uv = float2(xy.x - uOrigin.x, uOrigin.y - xy.y)/uScale; float aa = 0.75/uScale; float4 o = float4(0.0);
    float gl = mix(uRim.x, uRim.y, clamp(uL[11], 0.0, 1.0)), gr = mix(uRim.x, uRim.y, clamp(uR[11], 0.0, 1.0));
    float2 a = eye(uv, float2(uL[0],uL[1]), float2(uL[2],uL[3]), float2(uL[4],uL[5]), uL[6], uL[7], uL[8], uL[9], 0.0);
    float2 b = eye(uv, float2(uR[0],uR[1]), float2(uR[2],uR[3]), float2(uR[4],uR[5]), uR[6], uR[7], uR[8], uR[9], 0.0);
    float ra = eye(uv, float2(uL[0],uL[1]), float2(uL[2],uL[3]), float2(uL[4],uL[5]), uL[6], uL[7], uL[8], uL[9], gl).x;
    float rb = eye(uv, float2(uR[0],uR[1]), float2(uR[2],uR[3]), float2(uR[4],uR[5]), uR[6], uR[7], uR[8], uR[9], gr).x;
    float rim = max(fill(ra, aa), fill(rb, aa));
    float3 col = float3(0.161, 0.149, 0.125); float3 ivory = float3(1.0, 0.968, 0.89);
    float fa = fill(a.x, aa), fb = fill(b.x, aa);
    float pa = fill(a.y, aa)*smoothstep(0.07, 0.20, uL[7] + uL[8]), pb = fill(b.y, aa)*smoothstep(0.07, 0.20, uR[7] + uR[8]);
    col = mix(col, ivory*(1.0 - pa), fa); col = mix(col, ivory*(1.0 - pb), fb);
    return half4(half3(col*rim), half(rim));
}
"""
    }
}
