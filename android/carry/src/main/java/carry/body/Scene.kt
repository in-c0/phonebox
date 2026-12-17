package carry.body

/** One thing on screen, in dp of the display. [id] stays the same while it scrolls. [text]: words or a small picture, kept only as a place. */
data class Thing(val id: Long, val box: Box, val text: Boolean, val tappable: Boolean, val ledge: Boolean, val scrolls: Boolean = false)

/** What is on screen. [blocked]: places whose touches belong to something Carry cannot judge: a game, another window. [at]: when the look began.
 *  [secret]: a window Carry cannot read or must not cover; Carry leaves the screen until it is gone. */
data class Scene(val app: String, val room: Box, val things: List<Thing> = emptyList(), val home: Boolean = false, val keyboard: Box? = null, val secret: Boolean = false, val full: Boolean = false, val blocked: List<Box> = emptyList(), val at: Long = 0) {
    fun find(id: Long) = things.firstOrNull { it.id == id }
}

/** Guesses where a moving thing is now from where it was seen: an answer from the app is a frame old when it can be drawn. Times in ns. */
class Pace { private val seen = ArrayDeque<Pair<Long, P>>(); private var of = 0L
    fun saw(id: Long, at: P, t: Long) { if (id != of) { seen.clear(); of = id }; seen.addLast(t to at); while (seen.size > 2 && t - seen.first().first > 50_000_000) seen.removeFirst() }
    /** How far it has gone since it was last seen. Nothing after 60 ms of silence: better late than somewhere it never was. */
    fun since(t: Long): P { val (t1, b) = seen.lastOrNull() ?: return P(); val (t0, a) = seen.first(); val age = (t - t1 + LEAD) / 1e9f; val span = (t1 - t0) / 1e9f
        if (span < .008f || age > .06f || age <= 0f || seen.size > 2 && seen[seen.size - 2].second == b && seen[seen.size - 3].second == b) return P(); return (b - a) * (age / span) }
    fun forget() = seen.clear()
    companion object { const val LEAD = 8_000_000L }        // it was in that place since the app's last frame, not since the answer
}

/** Where Carry may be. Runs after everything else and no [Nature] value can relax it, only ask for more space. */
object Keepout {
    /** At rest: no words or pictures, no button, not the keyboard. Standing on an edge is fine: that is above the thing. [standing] on one, it may
     *  hide the empty part of a large tappable thing, because in a list the row above is always there. Touches reach that row: only [mayTouch] allows taking one. */
    fun mayRest(b: Box, s: Scene, n: Nature, standing: Boolean): Boolean {
        if (s.secret || s.full || b.l < s.room.l || b.t < s.room.t || b.r > s.room.r || b.b > s.room.b) return false
        if (s.keyboard?.hits(b) == true) return false
        val gap = n["distance"]
        return s.things.none { (it.text && it.box.grow(gap, gap / 4).hits(b)) || (it.tappable && it.box.hits(b) && !(standing && it.box.w >= b.w * 2.2f && it.box.h >= b.h * 1.4f)) }
    }
    /** The owner's finger can reach Carry only where nothing of the app would lose the touch. */
    fun mayTouch(b: Box, s: Scene) = !s.secret && s.things.none { (it.tappable || it.scrolls) && it.box.hits(b) } && s.blocked.none { it.hits(b) } && s.keyboard?.hits(b) != true

    /** A tap at [p] that Carry took belongs to the app: something that takes touches is there [now] and was not when the finger came down. */
    fun owed(p: P, before: Scene, now: Scene): Boolean = !before.secret && !now.secret && !now.full && now.at > before.at && takes(p, now) && !takes(p, before)
    private fun takes(p: P, s: Scene): Boolean = s.things.any { it.tappable && it.box.contains(p) } || s.blocked.any { it.contains(p) }

    data class Seat(val at: P, val on: Thing?, val u: Float)
    /** Every place to sit, for a body of [w] x [h]: on top of things first, then the empty spots at the sides. */
    fun seats(s: Scene, w: Float, h: Float, n: Nature): List<Seat> {
        val out = ArrayList<Seat>()
        fun add(at: P, on: Thing?, u: Float) { if (mayRest(Box(at.x - w / 2, at.y - h / 2, at.x + w / 2, at.y + h / 2), s, n, on != null)) out += Seat(at, on, u) }
        for (t in s.things) if (t.ledge && t.box.w >= w * .5f) for (u in floatArrayOf(.12f, .5f, .88f)) add(P(t.box.l + t.box.w * u, t.box.t - h / 2 - FOOT), t, u)
        val r = s.room; var y = r.t + h
        while (y < r.b - h / 2) { for (x in floatArrayOf(r.l + w / 2 + SIDE, r.r - w / 2 - SIDE)) add(P(x, y), null, 0f); y += if (w < 48f) 8f else 48f }
        return out
    }
    /** The first edge below [at] that could hold it, as a height for the middle of the body. */
    fun floor(at: P, s: Scene, w: Float, h: Float): Float {
        val y = s.things.filter { it.ledge && at.x > it.box.l && at.x < it.box.r && it.box.t - h / 2 - FOOT >= at.y - 1f }.minOfOrNull { it.box.t }
        return minOf(y ?: s.keyboard?.t ?: s.room.b, s.keyboard?.t ?: s.room.b) - h / 2 - if (y == null) 0f else FOOT
    }
    const val FOOT = .75f
    const val SIDE = 8f            // leaning moves the outer eye this much further out
}
