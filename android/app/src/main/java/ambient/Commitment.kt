package ambient

/** Pure state machine. Only trusted local recognition may call authorize. */
class Commitment {
    data class Submission(val id: Long, val recipient: String, val text: String)
    private var recipient: String? = null
    private var draft = ""
    private var pending: Submission? = null
    private var sequence = 0L
    @Synchronized fun wake(target: String, verified: Boolean): Boolean {
        if (!verified || target.isBlank() || pending != null || draft.isNotEmpty()) return false
        recipient = target
        return true
    }
    @Synchronized fun append(text: String) {
        if (recipient != null && pending == null && text.isNotBlank()) draft = listOf(draft, text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
    }
    @Synchronized fun authorize(explicit: Boolean, trustedSpeaker: Boolean, echo: Boolean): Submission? {
        val target = recipient ?: return null
        if (!explicit || !trustedSpeaker || echo || draft.isBlank() || pending != null) return null
        return Submission(++sequence, target, draft).also { pending = it }
    }
    @Synchronized fun acknowledge(id: Long): Boolean {
        if (pending?.id != id) return false
        pending = null; draft = ""; return true
    }
    @Synchronized fun cancel(): Boolean {
        if (pending != null) return false
        draft = ""; recipient = null; return true
    }
    @Synchronized fun snapshot() = draft
}
