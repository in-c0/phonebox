package ambient
import java.util.UUID

/** Local state only; persistence and transport are separate responsibilities. */
class SessionBook {
    data class Submission(val id: String, val recipient: String, val text: String)
    private data class Session(var draft: String = "", var pending: Submission? = null)
    private val sessions = mutableMapOf<String, Session>()
    private var active: String? = null
    @Synchronized fun wake(target: String, verified: Boolean): Boolean {
        if (!verified || target.isBlank()) return false
        sessions.getOrPut(target) { Session() }; active = target; return true
    }
    @Synchronized fun append(target: String, text: String): Boolean {
        val s = sessions[target] ?: return false
        if (active != target || s.pending != null || text.isBlank()) return false
        s.draft = listOf(s.draft, text.trim()).filter { it.isNotEmpty() }.joinToString(" "); return true
    }
    @Synchronized fun authorize(target: String, explicit: Boolean, trustedSpeaker: Boolean, echo: Boolean): Submission? {
        val s = sessions[target] ?: return null
        if (active != target || !explicit || !trustedSpeaker || echo || s.draft.isBlank() || s.pending != null) return null
        return Submission(UUID.randomUUID().toString(), target, s.draft).also { s.pending = it }
    }
    @Synchronized fun acknowledge(target: String, id: String): Boolean {
        val s = sessions[target] ?: return false
        if (s.pending?.id != id) return false
        s.pending = null; s.draft = ""; return true
    }
    @Synchronized fun draft(target: String): String? = sessions[target]?.draft
}
