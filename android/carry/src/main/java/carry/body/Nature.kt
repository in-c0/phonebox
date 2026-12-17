package carry.body

import java.security.MessageDigest

/**
 * Everything about how Carry moves and behaves that the owner's feedback may change while it runs. Data, never code:
 * named numbers with fixed limits. Where Carry may NOT be (text at rest, dialogs, protected windows) is not here on
 * purpose; see [Keepout].
 */
class Nature private constructor(private val v: Map<String, Float>) {
    class Limit(val lo: Float, val def: Float, val hi: Float, val about: String)
    operator fun get(k: String): Float = v.getValue(k)
    fun with(change: Map<String, Float>) = Nature(v + change)
    /** Only what differs from the default: the part worth keeping, showing or handing to another Carry. */
    fun changes(): Map<String, Float> = v.filter { (k, x) -> x != LIMITS.getValue(k).def }.toSortedMap()
    override fun equals(other: Any?) = other is Nature && other.v == v
    override fun hashCode() = v.hashCode()

    companion object {
        /** Lengths in dp, times in s. Start values: design/CARRY-BODY.md. */
        val LIMITS: Map<String, Limit> = linkedMapOf(
            "speed" to Limit(80f, 780f, 1500f, "fastest own flight, dp/s"),
            "push" to Limit(300f, 3200f, 9000f, "strongest own acceleration, dp/s²"),
            "gravity" to Limit(0f, 1f, 2f, "weight, 1 = 1200 dp/s² at full tilt"),
            "inertia" to Limit(0f, 1f, 2f, "how much shaking moves it"),
            "bounce" to Limit(0f, .06f, .6f, "speed kept after a landing"),
            "drag" to Limit(.2f, 2.2f, 12f, "air resistance, 1/s"),
            "grip" to Limit(5f, 25f, 90f, "tilt in degrees at which it loses its footing; 90 = never"),
            "squash" to Limit(0f, 1f, 1.6f, "how much forces deform it"),
            "energy" to Limit(0f, 1f, 3f, "how often it moves by itself"),
            "curiosity" to Limit(0f, 1f, 3f, "how readily it looks at things"),
            "hop" to Limit(0f, .35f, 1f, "share of short trips made as hops"),
            "distance" to Limit(0f, 8f, 64f, "space kept from text at rest, dp"),
            "size" to Limit(40f, 64f, 112f, "width, dp"),
            "settings_text" to Limit(.85f, 1f, 1.6f, "text size in Carry's settings"),
            "settings_detail" to Limit(0f, 1f, 1f, "0 = only the few settings people use"),
        )
        val DEFAULT = Nature(LIMITS.mapValues { it.value.def })
    }
}

/** One accepted change. [parent] is the id it was made from, so versions can be compared and put back. */
data class Version(val id: String, val parent: String?, val at: Long, val why: String, val nature: Nature)

sealed interface Verdict { data class Accepted(val v: Version) : Verdict; data class Refused(val why: String) : Verdict }

/** The only way to change a [Nature]. Refusing changes nothing. The file holds no words the owner said, only [Version.why]. */
class Natures(private val load: () -> String?, private val save: (String) -> Unit, private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile var now: Version = Version(idOf(null, Nature.DEFAULT), null, 0, "as born", Nature.DEFAULT); private set
    private val past = ArrayList<Version>()
    val history: List<Version> get() = synchronized(this) { past.toList() }
    init { past += now; runCatching { read(load().orEmpty()) } }

    @Synchronized fun propose(change: Map<String, Float>, why: String): Verdict {
        for ((k, x) in change) { val l = Nature.LIMITS[k] ?: return Verdict.Refused("unknown: $k")
            if (!x.isFinite() || x < l.lo || x > l.hi) return Verdict.Refused("$k must be between ${l.lo} and ${l.hi}") }
        val next = now.nature.with(change)
        if (next == now.nature) return Verdict.Refused("it is already like that")
        Rehearsal.fails(next)?.let { return Verdict.Refused(it) }
        return Verdict.Accepted(keep(Version(idOf(now.id, next), now.id, clock(), why.replace('\n', ' ').replace('\t', ' ').take(80), next)))
    }
    /** Puts back the version before the one in use. A new entry, so going back can be undone too. */
    @Synchronized fun revert(): Verdict { val p = past.lastOrNull { it.id == now.parent } ?: return Verdict.Refused("this is how I was born"); return to(p) }
    @Synchronized fun to(v: Version): Verdict {
        val known = past.lastOrNull { it.id == v.id } ?: return Verdict.Refused("I do not know that version")       // what was kept, not what the caller says it was
        if (known.nature != Nature.DEFAULT) Rehearsal.fails(known.nature)?.let { return Verdict.Refused(it) }                // accepted by an older version of these rules, perhaps
        return Verdict.Accepted(keep(known.copy(at = clock())))
    }
    private fun keep(v: Version): Version { past += v; while (past.size > KEPT) past.removeAt(1); now = v; save(write()); return v }

    /** What another Carry needs to become like this one. No history, no feedback text, no device or owner data. */
    fun export(): String = "carry-nature/1\n" + now.nature.changes().entries.joinToString("") { (k, x) -> "$k=$x\n" }
    fun import(text: String): Verdict {
        if (text.length > 4096) return Verdict.Refused("too long")
        val lines = text.trim().lines(); if (lines.firstOrNull() != "carry-nature/1") return Verdict.Refused("not a Carry nature")
        val m = LinkedHashMap<String, Float>()
        for (l in lines.drop(1).filter { it.isNotBlank() }) { val (k, x) = l.split('=', limit = 2).takeIf { it.size == 2 } ?: return Verdict.Refused("not name=value")
            if (m.put(k.trim(), x.trim().toFloatOrNull() ?: return Verdict.Refused("${k.take(20)} is not a number")) != null) return Verdict.Refused("${k.take(20)} appears twice") }
        // the whole nature, not a patch: names left out go back to how Carry is born
        return propose(Nature.LIMITS.mapValues { it.value.def } + m, "from another Carry")
    }

    private fun write() = past.joinToString("\n") { v -> listOf(v.id, v.parent ?: "-", v.at, v.why, v.nature.changes().entries.joinToString(",") { "${it.key}=${it.value}" }).joinToString("\t") }
    private fun read(s: String) {
        val all = s.lines().filter { it.isNotBlank() }.mapNotNull { l -> val f = l.split('\t'); if (f.size != 5) return@mapNotNull null
            val c = f[4].split(',').filter { it.isNotEmpty() }.associate { p -> p.substringBefore('=') to (p.substringAfter('=').toFloatOrNull() ?: return@mapNotNull null) }
            if (c.any { (k, x) -> Nature.LIMITS[k]?.let { x in it.lo..it.hi } != true }) return@mapNotNull null      // a damaged or older file never gets past the limits
            Version(f[0], f[1].takeIf { it != "-" }, f[2].toLongOrNull() ?: 0, f[3], Nature.DEFAULT.with(c)) }
        if (all.isNotEmpty()) { past.clear(); past += all; now = all.lastOrNull { it.nature == Nature.DEFAULT || Rehearsal.fails(it.nature) == null } ?: now }
    }
    companion object { private const val KEPT = 60
        private fun idOf(parent: String?, n: Nature) = MessageDigest.getInstance("SHA-256").digest((parent.orEmpty() + n.changes()).toByteArray()).take(6).joinToString("") { "%02x".format(it) } }
}
