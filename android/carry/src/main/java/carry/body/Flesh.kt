package carry.body

import kotlin.math.*

/** Places and speeds in dp, x right, y down. */
data class P(val x: Float = 0f, val y: Float = 0f) {
    operator fun plus(o: P) = P(x + o.x, y + o.y); operator fun minus(o: P) = P(x - o.x, y - o.y); operator fun times(k: Float) = P(x * k, y * k)
    val len get() = hypot(x, y); val ok get() = x.isFinite() && y.isFinite()
    fun atMost(m: Float) = if (len > m) this * (m / len) else this
}
data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w get() = r - l; val h get() = b - t; val centre get() = P((l + r) / 2, (t + b) / 2)
    fun grow(d: Float) = Box(l - d, t - d, r + d, b + d)
    fun grow(x: Float, y: Float) = Box(l - x, t - y, r + x, b + y)
    operator fun contains(p: P) = p.x > l && p.x < r && p.y > t && p.y < b
    fun hits(o: Box) = l < o.r && o.l < r && t < o.b && o.t < b
}

/** What the phone's sensors say, in screen directions, already corrected for how the display is turned. */
data class Feel(
    /** Change of gravity from the way the phone is usually held, m/s². Zero when held still. */ val tilt: P = P(),
    /** Movement of the phone itself, m/s². */ val shake: P = P(),
    /** Gravity itself along the screen, m/s². Flat on a table this is zero: nothing can fall. */ val down: P = P(0f, 9.81f),
)

/** What the eyes are asked to look like: the renderer knows nothing else. Lengths are shares of the body's width. */
data class Posture(val lidL: Float = 1f, val lidR: Float = 1f, val gaze: P = P(), val squash: P = P(1f, 1f), val lag: P = P(), val lean: Float = 0f, val uneven: Float = 0f)

/** What the body should do now. A motion policy turns one of these, and the senses, into forces. */
sealed interface Aim {
    data class Rest(val on: P? = null) : Aim                      // stay where you stand, held by what you stand on
    data class Go(val to: P, val hop: Boolean = false) : Aim      // under its own power
    data class Held(val at: P) : Aim                              // between the owner's fingers
    object Fall : Aim                                             // no footing
}
data class Body(val at: P, val vel: P = P(), val press: Float = 0f, val pressVel: Float = 0f, val tail: P = P(), val tailVel: P = P(), val lean: Float = 0f, val leanVel: Float = 0f)

/**
 * The replaceable part: how Carry moves. Returns an acceleration, dp/s². It cannot place the body, see the screen's
 * contents or switch off a limit: [Flesh] applies the speed limit, the walls and the keep-out after it. A learned
 * policy (Track B) takes the place of [Animal] here.
 */
fun interface Motion { fun push(b: Body, aim: Aim, f: Feel, n: Nature): P }

/** An animal: accelerates towards where it wants to be and brakes in time, so every trip has its own duration. */
object Animal : Motion {
    const val WEIGHT = 1200f / 9.81f        // dp/s² for each m/s² of gravity along the screen
    const val JOLT = 60f
    override fun push(b: Body, aim: Aim, f: Feel, n: Nature): P = when (aim) {
        is Aim.Rest -> (aim.on?.let { (it - b.at) * 500f } ?: P()) - b.vel * 44f
        is Aim.Held -> (aim.at - b.at) * 650f - b.vel * 48f
        Aim.Fall -> f.down * (WEIGHT * n["gravity"]) - f.shake * (JOLT * n["inertia"]) - b.vel * n["drag"]
        is Aim.Go -> {
            val way = aim.to - b.at; val d = way.len; val max = n["push"]
            // the speed from which it can still stop at the target with 70 % of its strength, and gently at the very end
            val want = if (d < .01f) P() else way * (minOf(n["speed"], sqrt(2 * .7f * max * d), d * 14f) / d)
            ((want - b.vel) * 22f).atMost(max) - f.shake * (JOLT * .4f * n["inertia"])
        }
    }
}

/** Mass, walls, and what forces do to two soft eyes. Same result at any frame rate. */
class Flesh(var at: P, var motion: Motion = Animal) {
    var body = Body(at); private set
    /** Speed of the last contact, dp/s; the mind reads it once to react. */
    var hit = 0f; private set
    fun place(p: P) { body = Body(p); at = p }
    fun carry(d: P) { body = body.copy(at = body.at + d); at = body.at }      // what it stands on moved: go with it, no lag, no force
    fun throwAt(v: P) { body = body.copy(vel = v.atMost(THROWN)) }

    /** [floor]: height of the edge under it while falling, for the middle of the body. */
    fun step(dt0: Float, aim: Aim, f: Feel, n: Nature, room: Box, floor: Float?) {
        hit = 0f; val dt = dt0.coerceIn(0f, .05f); val k = ceil(dt / .004f).toInt(); if (k == 0) return; val h = dt / k
        repeat(k) {
            val b = body; var a = motion.push(b, aim, f, n); if (!a.ok) a = P(); a = a.atMost(60_000f)
            var v = (b.vel + a * h).atMost(if (aim is Aim.Held) 4000f else if (aim is Aim.Go) n["speed"] else if (b.vel.len > FALLING) THROWN else FALLING)
            var p = b.at + v * h; var bump = 0f; val bounce = n["bounce"]
            if (aim is Aim.Fall && floor != null && b.at.y <= floor && p.y >= floor && v.y >= 0) { bump = v.y; p = P(p.x, floor); v = P(v.x * exp(-h * (if (bump > 120f) 60f else 2.6f)), -v.y * bounce) }   // slides on, with a little friction
            if (p.x < room.l || p.x > room.r) { bump = maxOf(bump, abs(v.x)); v = P(-v.x * bounce, v.y) }
            if (p.y < room.t || p.y > room.b) { bump = maxOf(bump, abs(v.y)); v = P(v.x, -v.y * bounce) }
            p = P(p.x.coerceIn(room.l, maxOf(room.l, room.r)), p.y.coerceIn(room.t, maxOf(room.t, room.b)))
            // softness: pressed flat by a landing, stretched along the way while gaining speed; one recovery, no wobble
            var pv = b.pressVel + bump * 1.15f * .01f + (-420f * b.press - 39f * b.pressVel) * h; val pr = (b.press + pv * h).coerceIn(-1f, 1f); if (abs(pr) == 1f) pv = 0f
            // the second eye is tied to the first by something elastic
            val tv = b.tailVel + (a * -.016f * 60f - b.tail * 500f - b.tailVel * 44f) * h; val tail = (b.tail + tv * h).atMost(4f)
            val wantLean = ((v.x / 780f) * 5f + brace(f.tilt.x) * n["gravity"]).coerceIn(-22f, 22f)
            val lv = b.leanVel + ((wantLean - b.lean) * 220f - b.leanVel * 30f) * h
            body = Body(p, v, pr, pv, tail, tv, b.lean + lv * h, lv); hit = maxOf(hit, bump)
        }
        at = body.at
    }
    /** Degrees it leans for a sideways pull: nothing within 3 degrees of level, so a trembling hand does not show. */
    private fun brace(x: Float): Float { val deg = Math.toDegrees(asin((x / 9.81f).coerceIn(-1f, 1f)).toDouble()).toFloat(); return if (abs(deg) < 3f) 0f else (deg - sign(deg) * 3f) * .9f }
    val still get() = body.run { vel.len < 2f && abs(press) < .01f && abs(pressVel) < .05f && tail.len < .05f && tailVel.len < 1f && abs(leanVel) < .3f }
    /** Width and height factors: volume is roughly kept. */
    fun squash(n: Nature): P { val s = n["squash"]; val go = (body.vel.len / 1500f).coerceAtMost(1f) * .06f * s; val p = body.press * .13f * s
        val flat = body.vel.len > 1f && abs(body.vel.x) > abs(body.vel.y)
        return P((1 + p + if (flat) go else -go).coerceIn(.85f, 1.16f), (1 - p + if (flat) -go else go).coerceIn(.85f, 1.16f)) }
    companion object { const val THROWN = 1500f; const val FALLING = 1200f }
}

/** Tries a nature before it is used: a trip, a throw, hard shaking, then quiet. It must stay finite, arrive and come to rest. */
object Rehearsal {
    fun fails(n: Nature): String? {
        for (dt in listOf(1 / 120f, 1 / 60f, 1 / 20f)) {
            val room = Box(32f, 32f, 380f, 900f); val b = Flesh(P(60f, 800f)); var t = 0f; val goal = P(300f, 120f)
            while (t < 20f && (b.at - goal).len > 2f) { b.step(dt, Aim.Go(goal), Feel(), n, room, null); t += dt; if (!b.at.ok) return "it would lose control" }
            if ((b.at - goal).len > 2f) return "it would never arrive"
            b.throwAt(P(1500f, -900f)); t = 0f
            while (t < 3f) { b.step(dt, Aim.Fall, Feel(shake = P(30f * sin(t * 40f), 20f)), n, room, 700f); t += dt; if (!b.at.ok || !b.body.vel.ok) return "it would lose control" }
            t = 0f; while (t < 6f) { b.step(dt, Aim.Rest(), Feel(), n, room, null); t += dt }
            if (!b.still) return "it would never come to rest"
        }
        return null
    }
}
