package carry

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** Visual motion only. Carries no readiness, permission or execution authority. */
class EyeMotion {
    private var current: Look = Look.ASLEEP
    private var started = -1L
    private var sources = arrayOf(rest(-1f), rest(1f))
    private var nowPoses = sources.map { it.copyOf() }.toTypedArray()
    private var reducedBefore = false
    private var blinkAt = Long.MAX_VALUE
    private var lastNow = -1L
    var moving = false; private set

    // GLSL uLeft/uRight layout, in the approved shader's aspect-corrected coordinates.
    private fun pose(side: Float, upper: Float, lower: Float, curvature: Float, intensity: Float,
                     x: Float = 0f, y: Float = 0f, width: Float = 1f, height: Float = 1f,
                     gazeX: Float = -side * .12f, gazeY: Float = .12f,
                     tilt: Float = -side * .06f, tension: Float = 0f) = floatArrayOf(
        side * .155f + x, y, .116f * width, .132f * height,
        gazeX, gazeY, tilt, upper, lower, curvature, tension, intensity)
    private fun rest(side: Float) = pose(side,.035f,.0252f,-.22f,.45f,gazeX=0f,gazeY=0f)
    private fun target(l: Look, s: Float): FloatArray = when(l) {
        Look.ASLEEP -> rest(s)
        Look.READY -> pose(s,1f,.72f,0f,1f)
        Look.LISTENING -> pose(s,1.04f,.78f,0f,1f,width=.76f,height=.94f+.25f*heard,gazeX=-s*.09f)  // a little taller the louder you speak
        Look.TRANSCRIBING -> pose(s,.52f,.63f,-.04f,.93f,gazeY=-.24f)
        Look.UNDERSTOOD -> pose(s,.80f,.34f,.12f,1f,y=.034f,width=1.10f,gazeY=.30f)                // lifted brows
        Look.WAITING -> pose(s,.92f,.66f,0f,1f,width=.80f,height=.84f,gazeX=0f,gazeY=.10f,tilt=0f)  // patient: even, smaller
        Look.THINKING -> pose(s,if(s>0) .95f else .62f,.50f,.015f,.96f,gazeX=.36f,gazeY=.34f,tilt=-s*.08f)
        Look.ACTING -> pose(s,.56f,.74f,0f,1f,y=-.022f,width=.84f,height=.90f,gazeX=0f,gazeY=-.34f)  // lids lowered, on the work
        Look.CHECKING -> pose(s,.50f,.46f,0f,1f,x=-s*.030f,width=.92f,height=.92f,gazeX=-s*.22f,gazeY=0f)  // drawn together
        Look.DONE -> pose(s,.50f,0f,.42f,1f,height=1.08f,gazeX=0f,gazeY=-1.35f,tilt=0f)               // smiling lids, no pupils
        Look.UNSURE -> pose(s,if(s>0) .98f else .46f,if(s>0) .72f else .50f,0f,1f,gazeX=-.34f,gazeY=.06f,tilt=s*.10f)
        Look.REFUSED -> pose(s,.60f,.56f,0f,1f,width=1.16f,gazeX=0f,gazeY=0f,tilt=0f)  // calm and firm, level
        Look.FAILED -> pose(s,.34f,.50f,-.10f,.86f,y=-.016f,gazeX=0f,gazeY=-.26f,tilt=-s*.24f)  // outer corners down a little
        Look.STOPPING -> pose(s,.90f,.72f,0f,1f,x=s*.022f,width=.58f,height=.88f,gazeX=0f,gazeY=.04f,tilt=0f)  // composed, drawn apart
        Look.STOPPED -> pose(s,.40f,.40f,0f,.92f,y=-.030f,width=.90f,height=.90f,gazeX=0f,gazeY=0f,tilt=0f)  // at rest, awake
    }
    private fun ease(t: Float): Float { val v=t.coerceIn(0f,1f); return v*v*(3f-2f*v) }
    private fun mix(a: FloatArray,b: FloatArray,t: Float): FloatArray { val f=ease(t); return FloatArray(a.size){ a[it]+(b[it]-a[it])*f } }
    private fun track(from: FloatArray, to: FloatArray, side: Float, elapsed: Long, waking: Boolean, closing: Boolean): FloatArray {
        if (closing) {
            // Existing readiness contract: close promptly on a failed check. Upper lid leads;
            // a short squeeze relaxes to the exact sleeping crescent. Never open on a failed check.
            val t=(elapsed/120f).coerceIn(0f,1f)
            val p=mix(from,to,t)
            p[7]=mix(from,to,(t*1.6f).coerceAtMost(1f))[7]
            p[8]=mix(from,to,((t-.14f)/.86f).coerceIn(0f,1f))[8]
            p[10]+= .35f * (1f-abs(2f*t-1f))
            return p
        }
        if (!waking) return mix(from,to,elapsed/240f)
        // Authored visual acting: anticipation, independent peek, overshoot, elastic recovery.
        // The timing is compressed from the Shadertoy study for live phone feedback.
        val t=elapsed-(if(side>0) 135L else 0L)
        val squeeze=mix(from,rest(side).also { it[1]=-.016f; it[2]*=1.20f; it[3]*=.80f; it[7]=.015f; it[8]=.015f; it[10]=.55f },1f)
        val peek=pose(side,.32f,.20f,-.12f,.65f,width=1.04f,height=.93f,gazeX=-side*.20f,gazeY=.04f,tilt=-side*.14f)
        val stretch=to.copyOf().also { it[1]+=.025f; it[2]*=.82f; it[3]*=1.38f; it[5]+=.18f; it[6]+=side*.08f }
        val recoil=to.copyOf().also { it[1]-=.008f; it[2]*=1.12f; it[3]*=.85f; it[5]-=.12f }
        return when {
            t<=0 -> from.copyOf()
            t<140 -> mix(from,squeeze,t/140f)
            t<350 -> mix(squeeze,peek,(t-140)/210f)
            t<520 -> mix(peek,stretch,(t-350)/170f)
            t<740 -> mix(stretch,recoil,(t-520)/220f)
            else -> mix(recoil,to,(t-740)/240f)
        }
    }
    private var waking = false
    private var heard = .4f
    fun sample(l: Look, now: Long, reduced: Boolean, level: Float = .4f): Array<FloatArray> {
        val actual = if(lastNow < 0L) now else maxOf(now,lastNow)
        if (started < 0L) started=actual
        if (l!=current || reduced!=reducedBefore) {
            sources=nowPoses.map{it.copyOf()}.toTypedArray()
            waking=current==Look.ASLEEP && l==Look.READY && !reduced          // only for waking up; a command must not wait 1.1 s to be shown
            current=l; started=actual; reducedBefore=reduced
            blinkAt=if(l==Look.READY || l==Look.ACTING) actual+4600L else Long.MAX_VALUE
        }
        val dt = if(lastNow < 0L) 0L else actual-lastNow
        val loud=level.coerceIn(0f,1f); heard = if(reduced) .4f else heard+(loud-heard)*(1f-exp(-dt/(if(loud>heard) 70f else 160f)))
        lastNow=actual
        val elapsed=actual-started
        val length=if(l==Look.ASLEEP) 120L else if(waking) 1115L else 240L
        nowPoses=Array(2) { i -> val s=if(i==0) -1f else 1f; val to=target(l,s)
            if(reduced) to else track(sources[i],to,s,elapsed,waking,l==Look.ASLEEP) }
        moving=!reduced && (elapsed<length || l==Look.LISTENING)
        if (!reduced && blinkAt!=Long.MAX_VALUE && actual>=blinkAt) {
            val t=actual-blinkAt
            if(t>=270L) blinkAt=actual+4600L+actual%1900L
            else { moving=true; val close=if(t<105L) ease(t/105f) else 1f-ease((t-105L)/165f)
                for(p in nowPoses) { p[7]=p[7]*(1f-close)+.035f*close; p[8]=p[8]*(1f-close)+.0252f*close; p[9]=p[9]*(1f-close)-.22f*close } }
        }
        return nowPoses
    }

    /** The outlines that eyes.frag fills, as x, y pairs with y up, for the panel and the tests. */
    companion object {
        private fun place(e: FloatArray, x: Float, y: Float, out: FloatArray, i: Int) { val c=cos(e[6]); val s=sin(e[6]); val px=x*e[2]; val py=y*e[3]; out[i]=e[0]+c*px-s*py; out[i+1]=e[1]+s*px+c*py }
        fun lids(e: FloatArray, n: Int = 32): FloatArray { val out=FloatArray(4*n)
            for(i in 0 until 2*n) { val top=i<n; val x=-cos((if(top) i else 2*n-1-i)*PI.toFloat()/(n-1)); val m=maxOf(0f,1f-x*x); val arch=sqrt(m)
                val up=e[9]*m+arch*e[7]*(1f-.15f*x)-e[10]*.012f*arch; val low=e[9]*m-arch*e[8]+e[10]*.008f*arch
                place(e,x,if(top) maxOf(up,low) else low,out,2*i) }
            return out }
        fun pupil(e: FloatArray, n: Int = 32): FloatArray { val out=FloatArray(2*n); for(i in 0 until n) { val a=2*PI.toFloat()*i/n; place(e,e[4]+.25f*cos(a),e[5]+.43f*sin(a),out,2*i) }; return out }
        fun pupilStrength(e: FloatArray): Float { val t=((e[7]+e[8]-.07f)/.13f).coerceIn(0f,1f); return t*t*(3f-2f*t) }
    }
}
