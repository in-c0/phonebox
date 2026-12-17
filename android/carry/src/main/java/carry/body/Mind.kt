package carry.body

import kotlin.math.*
import kotlin.random.Random

enum class Doing { GONE, SIT, LOOK, READY_TO_GO, FLY, LAND, HELD, TUMBLE, SLIP, DIZZY }

/** What Carry's other half (listening, thinking, acting) is doing. Comes from the real service, never invented. */
enum class Work { NONE, ASLEEP, LISTENING, READING, THINKING, ACTING, DONE, REFUSED, FAILED }

/**
 * Decides where Carry is and what it attends to. Small rules, no language model: L1 reflexes (dialogs, touch, falls),
 * L2 footing, L3 attention, L4 going somewhere. Everything it shows follows from what it sees and feels. Times in s, lengths in dp.
 */
class Mind(at: P, private val rnd: Random = Random.Default) {
    val flesh = Flesh(at); var doing = Doing.SIT; private set
    var nature = Nature.DEFAULT
    var reduced = false                     // the phone's "remove animations": no trips, no lean, changes place unseen
    var work = Work.NONE; set(v) { if (v != field) { if (field == Work.ASLEEP || v == Work.ASLEEP) lidsAt = now; field = v; wokeAt = now } }
    private var scene = Scene("", Box(0f, 0f, 400f, 900f)); private var now = 0f; private var since = 0f
    private var seat: Keepout.Seat? = null; private var trip: Keepout.Seat? = null; private var tripHop = false
    private var lidsAt = -9f; private var look: P? = null; private var lookUntil = 0f; private var wokeAt = 0f; private var nextIdle = 40f; private var nextBlink = 4f
    private var blinkAt = -9f; private var lostGripFor = 0f; private var finger = P(); private var dizzyOkAt = 0f; private val turns = ArrayDeque<Float>(); private var lastShake = P()
    private var badSeatFor = 0f; private var opened = -9f; private var ownMoves = ArrayDeque<Float>(); private var lastNotice = -99f; private var hardness = 0f; private var readyTo = .12f
    val size get() = P(nature["size"], nature["size"] * .46f)
    val box get() = flesh.at.let { Box(it.x - size.x / 2, it.y - size.y / 2, it.x + size.x / 2, it.y + size.y / 2) }
    val visible get() = doing != Doing.GONE
    /** The thing it sits on or is on its way to; 0 for none. */
    val sitsOn get() = (seat ?: trip)?.on?.id ?: 0L
    /** Time passed without frames: plans and blinks move on, the body was still. */
    fun idleFor(s: Float) { now += s.coerceAtLeast(0f); since = minOf(since, now) }
    /** Nothing to draw until something happens: no frames at all. */
    val resting get() = (doing == Doing.SIT || doing == Doing.GONE) && flesh.still && now - blinkAt > .4f && now - since > 1.4f && (look == null) && now - wokeAt > .6f
    /** When to look again although nothing happened. */
    fun nextWake(): Float = if (doing == Doing.GONE) 60f else maxOf(.05f, minOf(if (asleep) 600f else nextBlink, if (asleep || nature["energy"] == 0f) 600f else nextIdle) - now)
    private val asleep get() = work == Work.ASLEEP
    private fun enter(d: Doing) { if (doing != d) { doing = d; since = now } }

    // ---- what happens around it
    fun see(s: Scene) {
        val was = scene; scene = s
        if (s.secret || s.full) { if (doing != Doing.HELD) enter(Doing.GONE); return }
        val st = seat
        if (st?.on != null && was.app == s.app && (doing == Doing.SIT || doing == Doing.LOOK || doing == Doing.LAND)) {
            val t = s.find(st.on.id)
            if (t == null) { seat = null } else {
                val to = P(t.box.l + t.box.w * st.u, t.box.t - size.y / 2 - Keepout.FOOT); val d = to - (flesh.at - ahead)
                if (d.len > 160f) { seat = null; enter(Doing.SLIP) }                                   // a list reused this row for something else: let go of it
                else if (d.len > .01f) { flesh.carry(d); hardness = minOf(1f, hardness + d.len / 60f); wakeAgain() }       // rides it exactly; only the eyes brace
                if (seat != null) seat = st.copy(at = to, on = t)
            }
        }
        trip?.on?.let { t -> s.find(t.id)?.let { m -> trip = trip!!.copy(at = P(m.box.l + m.box.w * trip!!.u, m.box.t - size.y / 2 - Keepout.FOOT), on = m) } ?: run { trip = null } }
        if (was.app != s.app) { opened = now; seat = null; trip = null }        // the same Carry, at the same spot, in another app
        if ((doing == Doing.SIT || doing == Doing.LOOK) && !fine) wakeAgain()       // something came under it while it was still
        if (doing == Doing.GONE) { enter(Doing.SIT); if (!settledHere()) jumpTo(best()) }
    }
    /** The thing it sits on was seen at [b], or is gone. Everything else is taken to be where it was, until the next full look. */
    fun moved(id: Long, b: Box?) { if (id != sitsOn || scene.find(id) == null || scene.find(id)?.box == b) return
        see(scene.copy(things = if (b == null) scene.things.filter { it.id != id } else scene.things.map { if (it.id == id) it.copy(box = b) else it })) }
    /** How far the thing under it must have moved since it was seen. Set before each step. */
    var ahead = P(); set(v) { val riding = seat?.on != null && (doing == Doing.SIT || doing == Doing.LOOK || doing == Doing.LAND); val to = if (riding) v else P(); if (to != field) { if (riding) flesh.carry(to - field); field = to } }
    /** [from]: where it appeared, if known. A glance; never a trip. */
    fun notice(from: P?) { if (now - lastNotice < 15f / maxOf(.3f, nature["curiosity"]) || nature["curiosity"] == 0f || asleep || doing == Doing.GONE) return
        lastNotice = now; attend(from ?: P(scene.room.centre.x, scene.room.t - 20f), 1.1f) }
    /** Something the owner or Carry itself touches: worth a look, at most. */
    fun attend(at: P, forS: Float) { if (asleep || doing == Doing.HELD) return; look = at; lookUntil = now + forS; if (doing == Doing.SIT) enter(Doing.LOOK) }
    fun wakeAgain() { wokeAt = now }
    /** The owner, or a command, wants it there. Not limited by how lively it is. */
    fun goTo(to: P) { best(to)?.let { start(it) } }

    /** The owner asked to play: for a while it may be grabbed anywhere it sits, even over something that scrolls. */
    fun play(forS: Float) { playUntil = now + forS; wakeAgain() }
    private var playUntil = -1f
    val mayTouch get() = doing == Doing.HELD || doing == Doing.SIT && flesh.still && (Keepout.mayTouch(box, scene) || now < playUntil && !scene.secret)
    fun grab(at: P) { if (doing == Doing.GONE) return; finger = at; seat = null; trip = null; look = null; enter(Doing.HELD) }
    fun drag(to: P) { finger = to }
    fun release(speed: P) { if (doing != Doing.HELD) return; if (reduced || speed.len < 60f) { seat = null; enter(Doing.SLIP); if (reduced) jumpTo(best()) } else { flesh.throwAt(speed); enter(Doing.TUMBLE) } }

    // ---- one moment
    fun step(dt: Float, f: Feel) {
        now += dt; hardness *= exp(-dt * 5f)
        if (doing == Doing.GONE) return
        shaken(f)
        val w = size.x; val h = size.y; val room = scene.room.grow(-w / 2 - Keepout.SIDE, -h / 2)
        val aim: Aim = when (doing) {
            Doing.HELD -> Aim.Held(finger)
            Doing.READY_TO_GO -> Aim.Rest(seat?.at)
            Doing.FLY -> trip?.let { Aim.Go(it.at, tripHop) } ?: Aim.Fall
            Doing.TUMBLE, Doing.SLIP -> Aim.Fall
            else -> Aim.Rest(seat?.at?.let { it + ahead })
        }
        val floor = if (aim == Aim.Fall) Keepout.floor(flesh.at, scene, w, h) else null
        if (!(reduced && aim !is Aim.Held)) flesh.step(dt, aim, f, nature, room, floor)
        when (doing) {
            Doing.READY_TO_GO -> if (now - since > readyTo) { if (trip == null) enter(Doing.SIT) else { seat = null; enter(Doing.FLY) } }
            Doing.FLY -> { val t = trip
                if (t == null) enter(Doing.SLIP)
                else if ((t.at - flesh.at).len < 1.2f && flesh.body.vel.len < 60f) { flesh.carry(t.at - flesh.at); seat = t; trip = null; enter(Doing.LAND) }
                else if (now - since > 6f) { trip = null; enter(Doing.SLIP) } }
            Doing.LAND -> if (now - since > .3f) enter(Doing.SIT)
            Doing.TUMBLE, Doing.SLIP -> {
                val low = floor != null && flesh.at.y >= floor - 1.5f; val calm = flesh.body.vel.len < 30f && now - since > .3f
                // with the phone flat there is no "down" to fall to: drift out, then go and sit somewhere
                if ((low && calm) || now - since > 4f || (calm && f.down.len * nature["gravity"] < 2f && now - since > .5f)) afterFall()
            }
            Doing.DIZZY -> if (now - since > .9f) enter(Doing.SIT)
            Doing.LOOK -> if (now > lookUntil) { look = null; enter(Doing.SIT) }
            else -> {}
        }
        if (doing == Doing.SIT || doing == Doing.LOOK) footing(dt, f)
        if (doing == Doing.SIT) idle()
        if (!asleep && now > nextBlink) { blinkAt = now; nextBlink = now + 5f + rnd.nextFloat() * 7f }
    }
    private fun shaken(f: Feel) {
        if (reduced) return
        if (f.shake.len > 14f && f.shake.x * lastShake.x + f.shake.y * lastShake.y < 0) { turns.addLast(now) }
        if (f.shake.len > 14f) lastShake = f.shake
        while (turns.isNotEmpty() && now - turns.first() > .65f) turns.removeFirst()
        if (turns.size >= 3 && now > dizzyOkAt && nature["inertia"] > 0f && doing != Doing.HELD && doing != Doing.DIZZY) { turns.clear(); dizzyOkAt = now + 15f; seat = null; trip = null; flesh.throwAt(f.shake * -12f); enter(Doing.TUMBLE); dizzy = true }
    }
    private var dizzy = false; private var armed = true; private var slippedAt = 0f
    private fun afterFall() { val d = dizzy; dizzy = false; seat = null
        if (settledHere()) enter(if (d) Doing.DIZZY else Doing.SIT) else { best()?.let { start(it) } ?: enter(Doing.SIT) } }
    /** Takes the edge under it as its seat if this is a fine place to rest. */
    private fun settledHere(): Boolean {
        val t = scene.things.firstOrNull { it.ledge && abs(it.box.t - Keepout.FOOT - box.b) < 3f && flesh.at.x in it.box.l..it.box.r }
        if (!Keepout.mayRest(box, scene, nature, t != null)) return false
        seat = Keepout.Seat(flesh.at, t, if (t == null) 0f else ((flesh.at.x - t.box.l) / t.box.w)); return true }

    private val fine get() = Keepout.mayRest(box, scene, nature, seat?.on != null)
    private fun footing(dt: Float, f: Feel) {
        // text or a button came under it: leave, after a moment, because lists flicker while they load
        if (fine || hardness > .05f) badSeatFor = 0f else badSeatFor += dt
        val patience = if (now - opened < 1.5f) .35f else if (hardness > .05f) .5f else .2f
        if (badSeatFor > patience) { badSeatFor = 0f; val s = best(); if (s == null) { enter(Doing.GONE) } else start(s); return }
        if (seat == null) settledHere()
        if (reduced || nature["grip"] >= 90f || nature["gravity"] == 0f) return
        val deg = Math.toDegrees(asin((f.tilt.x / 9.81f).coerceIn(-1f, 1f)).toDouble()).toFloat()
        if (!armed && (abs(deg) < 15f || abs(deg - slippedAt) > 8f + abs(slippedAt) * .25f)) armed = true       // a tilt that stays the same makes it fall once, not for ever
        if (!armed) return
        lostGripFor = if (abs(deg) > nature["grip"]) lostGripFor + dt else 0f
        if ((lostGripFor > .4f || lostGripFor > .1f && abs(deg) > 50f) && f.down.len > 2f) { armed = false; slippedAt = deg; lostGripFor = 0f; seat = null; wokeAt = now; flesh.throwAt(P(sign(f.tilt.x) * 90f, 0f)); enter(Doing.SLIP) }
    }
    private fun idle() {
        if (asleep || now < nextIdle) return
        val e = nature["energy"]; nextIdle = now + (25f + rnd.nextFloat() * 65f) / maxOf(.2f, e)
        if (e == 0f || scene.keyboard != null) return                                   // the owner is typing
        while (ownMoves.isNotEmpty() && now - ownMoves.first() > 600f) ownMoves.removeFirst()
        if (!reduced && ownMoves.size < (2 * e).roundToInt() && rnd.nextFloat() < (if (scene.home) .5f else .15f) * e) {
            val c = Keepout.seats(scene, size.x, size.y, nature).filter { (it.at - flesh.at).len > 60f }
            if (c.isNotEmpty()) { ownMoves.addLast(now); start(c[rnd.nextInt(c.size)]); return } }
        scene.things.filter { !it.text }.randomOrNull(rnd)?.let { attend(it.box.centre, .7f + rnd.nextFloat()) }
    }
    private fun best(near: P = flesh.at) = Keepout.seats(scene, size.x, size.y, nature).minByOrNull { (it.at - near).len * (if (it.on == null) 1.6f else 1f) }
    private fun start(s: Keepout.Seat) {
        if (reduced) { jumpTo(s); return }
        val d = (s.at - flesh.at).len; tripHop = d < 120f && rnd.nextFloat() < nature["hop"]; trip = s; look = null
        readyTo = if (doing == Doing.FLY) 0f else (.06f + d / 6000f).coerceAtMost(.15f); wokeAt = now; enter(if (doing == Doing.FLY) Doing.FLY else Doing.READY_TO_GO) }
    private fun jumpTo(s: Keepout.Seat?) { if (s == null) { enter(Doing.GONE); return }; flesh.place(s.at); seat = s; trip = null; enter(Doing.SIT) }

    // ---- how that looks
    fun posture(f: Feel): Posture {
        val b = flesh.body; val t = now - since
        val goal: P? = when (doing) { Doing.READY_TO_GO, Doing.FLY -> trip?.at; Doing.LOOK -> look; Doing.HELD -> null; else -> null }
        var gaze = goal?.let { val d = it - flesh.at; d * (1f / maxOf(80f, d.len)) } ?: P()
        if (goal == null && !reduced) { val g = f.tilt * (.06f * nature["gravity"]); if (g.len > .05f) gaze = g.atMost(.35f) }
        var open = when (work) { Work.LISTENING -> 1.06f; Work.READING -> .56f; Work.THINKING -> .86f; Work.REFUSED -> .48f; Work.FAILED -> .4f; else -> .92f }
        if (work == Work.THINKING && goal == null) gaze = P(.3f, -.3f)
        var odd = if (work == Work.THINKING) .2f else 0f
        when (doing) {
            Doing.READY_TO_GO -> open *= 1f - .25f * minOf(1f, t / .1f)
            Doing.FLY -> open *= .95f - .12f * minOf(1f, b.vel.len / 900f)
            Doing.LAND -> open *= .6f + .4f * minOf(1f, t / .26f)
            Doing.HELD -> { open *= .66f; gaze = (b.vel * -.0012f).atMost(.6f) }
            Doing.TUMBLE -> { open *= .5f; gaze = (b.vel * .0008f).atMost(.7f) }
            Doing.SLIP -> { open *= if (b.vel.y > 200f) 1.06f else .62f; gaze = P((b.vel.x * .002f).coerceIn(-.5f, .5f), .5f) }
            Doing.SIT -> { val lean = abs(b.lean); if (lean > 5f) open *= 1f - .35f * minOf(1f, (lean - 5f) / 15f) }    // braces
            Doing.DIZZY -> { val k = 1f - t / .9f; odd = .45f * k; open *= .45f + .5f * (1 - k); gaze = P((if (t < .35f) .5f else if (t < .6f) -.28f else .1f) * k, .2f * k) }
            else -> {}
        }
        open *= 1f - .3f * hardness.coerceAtMost(1f)                                     // braces while the list it sits on rushes
        fun lid(delay: Float): Float {
            if (asleep) return (1f - ease((now - lidsAt - delay) / .25f)) * open
            val bl = now - blinkAt - delay * .25f
            val c = if (bl < 0 || bl > .27f) 1f else if (bl < .105f) 1f - ease(bl / .105f) else ease((bl - .105f) / .165f)
            return open * c * ease((now - lidsAt - delay) / .22f)        // one eye opens first
        }
        return Posture(lid(0f), lid(.1f) * (1f - odd), P(gaze.x.coerceIn(-1f, 1f), gaze.y.coerceIn(-1f, 1f)), if (reduced) P(1f, 1f) else flesh.squash(nature), if (reduced) P() else b.tail, if (reduced) 0f else b.lean, odd)
    }
    private fun ease(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
}
