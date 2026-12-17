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
    var nature = Nature.DEFAULT; set(v) { field = v; fit = 0; wants = 0; here = v }
    /** [nature] as far as this screen has room for it: closer to the text, then smaller, for as long as it has to be. Never over the text. */
    private var here = Nature.DEFAULT; private var fit = 0; private var wants = 0
    private fun fitted(n: Nature, i: Int) = if (i == 0) n else n.with(mapOf("distance" to minOf(n["distance"], 2f), "size" to (if (i == 1) n["size"] else minOf(n["size"], if (i == 2) 48f else 28f))))
    private fun spots(): List<Keepout.Seat> {
        for (i in 0..3) { val m = fitted(nature, i); val w = m["size"]; val s = Keepout.seats(scene, w, w * .46f, m); if (s.isNotEmpty()) { wants = i; return s } }
        return emptyList() }
    /** How a Carry like [n] would fit on this screen: 0 as it wants, higher with less room, -1 not at all. */
    fun roomFor(n: Nature): Int { val s = scene; return if (s.secret || s.full) 0 else (0..3).firstOrNull { val m = fitted(n, it); Keepout.seats(s, m["size"], m["size"] * .46f, m).isNotEmpty() } ?: -1 }
    /** Takes on the size and distance of the place it is leaving for, and not before. */
    private fun take() { if (fit != wants) { fit = wants; here = fitted(nature, fit) } }
    private var wide = Nature.DEFAULT["size"]
    /** Grows or shrinks to what fits, standing on the same spot. */
    private fun resize(dt: Float) { val to = here["size"]; if (wide == to || to > wide && doing == Doing.READY_TO_GO) return; val was = wide       // grows in the air, not over what is next to it
        wide = if (reduced || dt <= 0f || abs(to - wide) < .2f) to else wide + (to - wide) * (1 - exp(-dt * 14f))
        val st = seat; if (st?.on != null && (doing == Doing.SIT || doing == Doing.LOOK)) { val d = P(0f, (was - wide) * .23f); flesh.carry(d); seat = st.copy(at = st.at + d) } }
    var reduced = false                     // the phone's "remove animations": no trips, no lean, changes place unseen
    var work = Work.NONE; set(v) { if (v != field) { if (field == Work.ASLEEP || v == Work.ASLEEP) lidsAt = now; field = v; wokeAt = now } }
    private var scene = Scene("", Box(0f, 0f, 400f, 900f)); private var now = 0f; private var since = 0f
    private var seat: Keepout.Seat? = null; private var trip: Keepout.Seat? = null; private var tripHop = false
    private var lidsAt = -9f; private var look: P? = null; private var lookUntil = 0f; private var wokeAt = 0f; private var nextIdle = 40f; private var nextBlink = 4f
    private var blinkAt = -9f; private var lostGripFor = 0f; private var finger = P(); private var dizzyOkAt = 0f; private val turns = ArrayDeque<Float>(); private var lastShake = P()
    private var badSeatFor = 0f; private var opened = -9f; private var ownMoves = ArrayDeque<Float>(); private var lastNotice = -99f; private var hardness = 0f; private var readyTo = .12f
    val size get() = P(wide, wide * .46f)
    val box get() = flesh.at.let { Box(it.x - size.x / 2, it.y - size.y / 2, it.x + size.x / 2, it.y + size.y / 2) }
    val visible get() = doing != Doing.GONE
    /** The thing it sits on or is on its way to; 0 for none. */
    val sitsOn get() = (seat ?: trip)?.on?.id ?: 0L
    /** Time passed without frames: plans and blinks move on, the body was still. */
    fun idleFor(s: Float) { now += s.coerceAtLeast(0f); since = minOf(since, now) }
    /** Nothing to draw until something happens: no frames at all. */
    val resting get() = doing == Doing.GONE || doing == Doing.SIT && flesh.still && now - blinkAt > .4f && now - since > 1.4f && (look == null) && now - wokeAt > .6f && wide == here["size"]
    /** When to look again although nothing happened. */
    fun nextWake(): Float = if (doing == Doing.GONE) 60f else maxOf(.05f, minOf(if (asleep) 600f else minOf(nextBlink, if (nature["energy"] == 0f) nextBlink else nextIdle) - now, if (playUntil > now) playUntil - now + .05f else 600f))
    private val asleep get() = work == Work.ASLEEP
    private fun enter(d: Doing) { if (doing != d) { doing = d; since = now } }

    // ---- what happens around it
    fun see(s: Scene) {
        val was = scene; scene = s
        if (s.secret || s.full) { flesh.place(flesh.at); trip = null; look = null; looks.clear(); enter(Doing.GONE); return }       // also out of the hand that holds it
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
        trip?.on?.let { t -> s.find(t.id)?.let { m -> trip = trip!!.copy(at = P(m.box.l + m.box.w * trip!!.u, m.box.t - here["size"] * .23f - Keepout.FOOT), on = m) } ?: run { trip = null } }
        if (was.app != s.app) { opened = now; seat = null; trip = null; if (fit > 0 && (doing == Doing.SIT || doing == Doing.LOOK)) best()?.let { start(it) } }        // the same Carry, at the same spot, in another app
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
        lastNotice = now; attend(from ?: P(scene.room.centre.x, scene.room.t - 20f), .42f) }
    /** Something the owner or Carry itself touches: worth a look, at most. */
    fun attend(at: P, forS: Float) { if (asleep || doing == Doing.HELD) return; look = at; lookUntil = now + forS; if (doing == Doing.SIT) enter(Doing.LOOK) }
    fun wakeAgain() { wokeAt = now }
    /** The owner, or a command, wants it there. Not limited by how lively it is. */
    fun goTo(to: P) { best(to)?.let { start(it) } }

    /** In the way: somewhere else, not just beside it. */
    fun aside() { if (doing == Doing.GONE) return; spots().filter { (it.at - flesh.at).len > 180f }.minByOrNull { (it.at - flesh.at).len }?.let { start(it) } }

    /** The owner asked to play: for a while it may be grabbed anywhere it sits, even over something that scrolls. */
    fun play(forS: Float) { playUntil = now + forS; wakeAgain() }
    private var playUntil = -1f
    val mayTouch get() = doing == Doing.HELD || (doing == Doing.SIT || doing == Doing.LOOK) && flesh.body.vel.len < 2f && (Keepout.mayTouch(box, scene) || now < playUntil && !scene.secret)
    fun grab(at: P) { if (doing == Doing.GONE) return; finger = at; seat = null; trip = null; look = null; enter(Doing.HELD) }
    fun drag(to: P) { finger = to }
    fun release(speed: P) { if (doing != Doing.HELD) return; if (reduced || speed.len < 60f) { seat = null; enter(Doing.SLIP); if (reduced) jumpTo(best()) } else { flesh.throwAt(speed); enter(Doing.TUMBLE) } }

    // ---- one moment
    fun step(dt: Float, f: Feel) {
        now += dt; hardness *= exp(-dt * 5f)
        if (doing == Doing.GONE) return
        shaken(f)
        resize(dt); val w = size.x; val h = size.y; val room = scene.room.grow(-w / 2 - Keepout.SIDE, -h / 2)
        val aim: Aim = when (doing) {
            Doing.HELD -> Aim.Held(finger)
            Doing.READY_TO_GO -> Aim.Rest(seat?.at)
            Doing.FLY -> trip?.let { Aim.Go(it.at, bow(it.at, room), pace(it.at)) } ?: Aim.Fall
            Doing.TUMBLE, Doing.SLIP -> Aim.Fall
            else -> Aim.Rest(seat?.at?.let { it + ahead })
        }
        val floor = if (aim == Aim.Fall) Keepout.floor(flesh.at, scene, w, h) else null
        hold(); if (!(reduced && aim !is Aim.Held)) flesh.step(dt, aim, f, nature, room, floor) else if (!flesh.still) flesh.place(flesh.at)
        when (doing) {
            Doing.READY_TO_GO -> if (now - since > readyTo) { if (trip == null) enter(Doing.SIT) else { seat = null; enter(Doing.FLY) } }
            Doing.FLY -> { val t = trip
                if (t == null) enter(Doing.SLIP)
                else if ((t.at - flesh.at).len < 6f && flesh.body.vel.len < 260f) { flesh.land(); arrived = true; seat = t; trip = null; enter(Doing.LAND) }
                else if (now - since > 6f) { trip = null; enter(Doing.SLIP) } }
            Doing.LAND -> if (now - since > .3f) { enter(Doing.SIT); if (arrived && nature["curiosity"] > 1.5f && !asleep) { looks.clear(); looks += flesh.at + P(110f * tripSide, -12f); attend(flesh.at + P(-110f * tripSide, 8f), .28f) }; arrived = false }      // and what have we here
            Doing.TUMBLE, Doing.SLIP -> {
                val low = floor != null && flesh.at.y >= floor - 1.5f; val calm = flesh.body.vel.len < 30f && now - since > .3f
                // with the phone flat there is no "down" to fall to: drift out, then go and sit somewhere
                if ((low && calm) || now - since > 4f || (calm && f.down.len * nature["gravity"] < 2f && now - since > .5f)) afterFall()
            }
            Doing.DIZZY -> if (now - since > DIZZY) enter(Doing.SIT)
            Doing.LOOK -> if (now > lookUntil) { look = looks.removeFirstOrNull(); if (look == null) enter(Doing.SIT) else lookUntil = now + .34f }
            else -> {}
        }
        if (doing == Doing.SIT || doing == Doing.LOOK) footing(dt, f)
        if (doing == Doing.SIT) idle()
        if (abs(flesh.bumped) > 150f || flesh.hit > 250f) winceAt = now
        if (doing == Doing.HELD || doing == Doing.READY_TO_GO) looks.clear()
        settle(dt, f)
        if (!asleep && now > nextBlink && (doing == Doing.SIT || doing == Doing.LOOK)) { blinkAt = now; nextBlink = now + 5f + rnd.nextFloat() * 7f }
    }
    /** Flights curve: out to the upper side, or towards the middle when going straight up or down, and straight in at the end. */
    private fun bow(to: P, room: Box): P { val d = to - flesh.at; val k = d.len / maxOf(tripLen, 1f) * (if (tripHop) .9f else .4f) * tripSide
        val p = to + P(d.y * k, -d.x * k); return P(p.x.coerceIn(room.l, maxOf(room.l, room.r)), p.y.coerceIn(room.t, maxOf(room.t, room.b))) - to }
    /** Never a steady cruise: quickest half way. A curious one slows down to look, then makes up its mind. */
    private fun pace(to: P): Float { val x = (1f - (to - flesh.at).len / maxOf(tripLen, 1f)).coerceIn(0f, 1f); val c = (nature["curiosity"] - 1f).coerceIn(0f, 1f)
        return (.55f + .45f * sin(PI.toFloat() * minOf(1f, x * 1.1f + .05f))) * (if (noticed == null) 1f else 1f - .5f * c * exp(-((x - .38f) / .1f).pow(2))) }
    private val along get() = trip?.let { 1f - (it.at - flesh.at).len / maxOf(tripLen, 1f) } ?: 0f
    /** Something it will pass, and not where it is going: what a curious one slows down for. */
    private var noticed: P? = null
    private val looks = ArrayDeque<P>()
    /** What the whole body does about its state: winds up, cranes, sways. */
    private fun hold() { val t = now - since; val to = trip?.at ?: look; val x = to?.let { ((it.x - flesh.at.x) / 120f).coerceIn(-1f, 1f) } ?: 0f
        flesh.turn = when (doing) { Doing.READY_TO_GO -> if (t < lead) 9f * x * (nature["curiosity"] - 1f).coerceIn(0f, 1f) else -6f * x; Doing.LOOK -> 4f * x; Doing.DIZZY -> 8f * exp(-t * 2.2f) * sin(t * 11f)
            Doing.TUMBLE -> 17f * exp(-t * .5f) * sin(t * 8.5f); Doing.SLIP -> if (flesh.body.vel.y < 60f) (if (t in .3f.. .46f) -22f * sign(flesh.body.vel.x) else 0f) else 9f * sin(t * 8f); else -> 0f }      // sliding: one last try to hold on, then none
        flesh.crouch = when (doing) { Doing.READY_TO_GO -> if (t < lead) -.5f * (nature["curiosity"] - 1f).coerceIn(0f, 1f) else .8f; Doing.LOOK -> if ((look?.y ?: 0f) < flesh.at.y) -.2f else .15f; else -> .6f * struggle } }
    private fun shaken(f: Feel) {
        if (reduced) return
        if (f.shake.len > 14f && f.shake.x * lastShake.x + f.shake.y * lastShake.y < 0) { turns.addLast(now) }
        if (f.shake.len > 14f) lastShake = f.shake
        while (turns.isNotEmpty() && now - turns.first() > .65f) turns.removeFirst()
        if (turns.size >= 3 && now > dizzyOkAt && nature["inertia"] > 0f && doing != Doing.HELD && doing != Doing.DIZZY) { turns.clear(); dizzyOkAt = now + 15f; seat = null; trip = null; flesh.throwAt(f.shake * -12f); enter(Doing.TUMBLE); dizzy = true }
    }
    /** 0..1: about to lose its footing. */
    private val struggle get() = if (seat == null && doing != Doing.SIT && doing != Doing.LOOK) 0f else (lostGripFor / .15f).coerceIn(0f, 1f)
    private var winceAt = -9f; private var arrived = false; private var lead = 0f; private var tripLen = 1f; private var tripSide = 1f
    private var dizzy = false; private var armed = true; private var slippedAt = 0f
    private fun afterFall() { val d = dizzy; dizzy = false; seat = null
        if (settledHere()) enter(if (d) Doing.DIZZY else Doing.LAND) else { best()?.let { start(it) } ?: enter(Doing.SIT) } }
    /** Takes the edge under it as its seat if this is a fine place to rest. */
    private fun settledHere(): Boolean {
        val t = scene.things.firstOrNull { it.ledge && abs(it.box.t - Keepout.FOOT - box.b) < 3f && flesh.at.x in it.box.l..it.box.r }
        if (!Keepout.mayRest(box, scene, here, t != null)) return false
        seat = Keepout.Seat(flesh.at, t, if (t == null) 0f else ((flesh.at.x - t.box.l) / t.box.w)); return true }

    private val fine get() = Keepout.mayRest(box, scene, here, seat?.on != null)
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
            val c = spots().filter { (it.at - flesh.at).len > 60f }
            if (c.isNotEmpty()) { ownMoves.addLast(now); start(c[rnd.nextInt(c.size)]); return } }
        scene.things.filter { !it.text }.randomOrNull(rnd)?.let { attend(it.box.centre, .7f + rnd.nextFloat()) }
    }
    private fun best(near: P = flesh.at) = spots().minByOrNull { (it.at - near).len * (if (it.on == null) 1.6f else 1f) }
    private fun start(s: Keepout.Seat) {
        take(); if (reduced) { jumpTo(s); return }
        val d = (s.at - flesh.at).len; noticed = if (nature["curiosity"] <= 1.5f || d < 160f) null else { val mid = flesh.at + (s.at - flesh.at) * .45f
            scene.things.filter { !it.text && it.id != s.on?.id && it.id != seat?.on?.id && it.box.w < 200f }.map { it.box.centre }.filter { (it - mid).len in 40f..190f }.minByOrNull { (it - mid).len } }
        tripHop = d < 120f && rnd.nextFloat() < nature["hop"]; val w = s.at - flesh.at; tripLen = d
        tripSide = if (abs(w.x) > .25f * d) sign(w.x) else if ((scene.room.centre.x - flesh.at.x) * w.y >= 0) 1f else -1f; trip = s; look = null
        lead = .1f + .15f * (nature["curiosity"] - 1f).coerceIn(0f, 1f)      // the eyes go first
        readyTo = if (doing == Doing.FLY) 0f else lead + (.06f + d / 6000f).coerceAtMost(.13f); wokeAt = now; enter(if (doing == Doing.FLY) Doing.FLY else Doing.READY_TO_GO) }
    private fun jumpTo(s: Keepout.Seat?) { if (s == null) { enter(Doing.GONE); return }; take(); resize(0f); flesh.place(s.at); seat = s; trip = null; enter(Doing.SIT) }

    // ---- how that looks
    private var openL = .92f; private var openR = .92f; private var gaze = P(); private var odd = 0f
    /** The eyes follow what [wish] asks: pupils first, then the left lid, then the right. Nothing on a face changes within one frame. */
    private fun settle(dt: Float, f: Feel) { val w = wish(f); fun k(s: Float) = if (reduced) 1f else 1f - exp(-dt / s)
        gaze += (w.gaze - gaze) * k(.02f); openL += (w.open - openL) * k(.028f); openR += (w.open - openR) * k(.055f); odd += (w.odd - odd) * k(.04f) }
    private class Wish(val open: Float, val gaze: P, val odd: Float)
    private fun wish(f: Feel): Wish {
        val b = flesh.body; val t = now - since; val fast = minOf(1f, b.vel.len / 900f)
        val goal: P? = when (doing) { Doing.FLY -> if (noticed != null && along in .14f.. .4f) noticed else trip?.at; Doing.READY_TO_GO -> trip?.at; Doing.LOOK -> look; else -> null }
        var gaze = goal?.let { val d = it - flesh.at; d * (1f / maxOf(80f, d.len)) } ?: P()
        if (goal == null && !reduced) { val g = f.tilt * (.06f * nature["gravity"]); if (g.len > .05f) gaze = g.atMost(.35f) }
        var open = when (work) { Work.LISTENING -> 1.06f; Work.READING -> .56f; Work.THINKING -> .86f; Work.REFUSED -> .48f; Work.FAILED -> .4f; else -> .92f }
        if (work == Work.THINKING && goal == null) gaze = P(.3f, -.3f)
        var odd = if (work == Work.THINKING) .2f else 0f
        when (doing) {
            Doing.READY_TO_GO -> if (t < lead) { open *= 1.08f; odd = .22f * (nature["curiosity"] - 1f).coerceIn(0f, 1f) } else open *= .8f
            Doing.FLY -> open *= 1f - .14f * fast
            Doing.LAND -> open *= .62f + .38f * minOf(1f, t / .22f)
            Doing.HELD -> { open *= if (t < .18f) 1.12f else .84f - .2f * fast; gaze = (b.vel * .0016f).atMost(.6f) }          // startled, then looks where it is taken
            Doing.TUMBLE, Doing.SLIP -> { open *= if (t < .16f) 1.12f else if (b.vel.y > 260f) 1.1f else .95f - .4f * fast; gaze = (b.vel * .0012f).atMost(.65f); odd = .26f * sin(t * 8.5f + .8f) * minOf(1f, .4f + fast) }   // wide when there is nothing under it
            Doing.SIT -> { open *= 1f - .28f * struggle; odd = maxOf(odd, .3f * struggle); if (struggle > 0f) gaze = P(sign(f.tilt.x) * .6f, .3f) }
            Doing.DIZZY -> { // the eyes overshoot three times, it screws them up to focus, fails once more, and then it has them
                gaze = when { t < .15f -> P(1f, -.1f); t < .3f -> P(-.8f, .25f); t < .45f -> P(.55f, .1f); t < .62f -> P(); t < .74f -> P(-.35f, .1f); else -> P() }
                open *= if (t < .45f) 1.06f else if (t < .62f) .55f else 1f; odd = if (t < .74f) .24f * (if ((t / .15f).toInt() % 2 == 0) 1f else -1f) else 0f }
            else -> {}
        }
        if (now - winceAt < .09f) open *= .5f
        return Wish(open * (1f - .3f * hardness.coerceAtMost(1f)), P(gaze.x.coerceIn(-1f, 1f), gaze.y.coerceIn(-1f, 1f)), odd)          // braces while the list it sits on rushes
    }
    fun posture(f: Feel): Posture {
        fun lid(open: Float, delay: Float): Float {
            if (asleep) return (1f - ease((now - lidsAt - delay) / .25f)) * open
            val bl = now - blinkAt - delay * .25f
            val c = if (bl < 0 || bl > .27f) 1f else if (bl < .105f) 1f - ease(bl / .105f) else ease((bl - .105f) / .165f)
            return open * c * ease((now - lidsAt - delay) / .22f)        // one eye opens first
        }
        val b = flesh.body; val still = P(1f, 1f)
        return Posture(lid(openL, 0f) * (1f - maxOf(0f, -odd)), lid(openR, .1f) * (1f - maxOf(0f, odd)), gaze, if (reduced) still else flesh.squash(nature), if (reduced) P() else b.tail, if (reduced) 0f else b.lean, odd, if (reduced) still else flesh.squash(nature, true))
    }
    private fun ease(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3 - 2 * t) }
    private companion object { const val DIZZY = 1f }
}
