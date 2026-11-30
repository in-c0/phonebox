package ambient

import java.io.*
import java.util.UUID

/** Store must atomically replace the entire snapshot or throw. Single writer only. */
interface SessionStore {
    fun load(): ByteArray?
    fun save(snapshot: ByteArray)
}

class SessionBook(private val store: SessionStore? = null) {
    data class Submission(val id: String, val recipient: String, val text: String)
    private data class Session(val draft: String = "", val pending: Submission? = null)
    private var sessions = store?.load()?.let(::decode) ?: emptyMap()
    private var active: String? = null // never restore microphone authorization
    private var failed = false

    private fun persist(next: Map<String, Session>) {
        check(!failed) { "Storage uncertain; reopen before continuing" }
        try { store?.save(encode(next)) } catch (e: Exception) { failed = true; active = null; throw e }
        sessions = next
    }
    @Synchronized fun wake(target: String, verified: Boolean): Boolean {
        if (failed || !verified || target.isBlank() || target.length > 128) return false
        if (target !in sessions) persist(sessions + (target to Session()))
        active = target; return true
    }
    @Synchronized fun append(target: String, text: String): Boolean {
        val s = sessions[target] ?: return false
        if (failed || active != target || s.pending != null || text.isBlank()) return false
        val draft = listOf(s.draft, text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        if (draft.length > 20000) return false
        persist(sessions + (target to s.copy(draft = draft))); return true
    }
    @Synchronized fun authorize(target: String, explicit: Boolean, trustedSpeaker: Boolean, echo: Boolean): Submission? {
        val s = sessions[target] ?: return null
        if (failed || active != target || !explicit || !trustedSpeaker || echo || s.draft.isBlank() || s.pending != null) return null
        val submission = Submission(UUID.randomUUID().toString(), target, s.draft)
        persist(sessions + (target to s.copy(pending = submission)))
        return submission
    }
    @Synchronized fun acknowledge(target: String, id: String): Boolean {
        val s = sessions[target] ?: return false
        if (failed || s.pending?.id != id) return false
        persist(sessions + (target to Session())); return true
    }
    @Synchronized fun cancel(target: String): Boolean {
        val s = sessions[target] ?: return false
        if (failed || active != target || s.pending != null) return false
        persist(sessions + (target to Session())); return true
    }
    @Synchronized fun draft(target: String): String? = sessions[target]?.draft
    /** For reconciliation only: never dispatch a recovered submission automatically. */
    @Synchronized fun unresolved(): List<Submission> = sessions.values.mapNotNull { it.pending }

    private fun encode(state: Map<String, Session>): ByteArray {
        require(state.size <= 256)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(1); out.writeInt(state.size)
            for ((target, s) in state) {
                out.writeUTF(target); out.writeUTF(s.draft); out.writeBoolean(s.pending != null)
                s.pending?.let { out.writeUTF(it.id) }
            }
        }
        return bytes.toByteArray()
    }
    private fun decode(bytes: ByteArray): Map<String, Session> {
        require(bytes.size <= 20_000_000)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == 1)
            val count = input.readInt(); require(count in 0..256)
            val result = mutableMapOf<String, Session>()
            repeat(count) {
                val target = input.readUTF(); val draft = input.readUTF()
                require(target.isNotBlank() && target.length <= 128 && target !in result)
                val pending = if (input.readBoolean()) {
                    val id = input.readUTF(); UUID.fromString(id); require(draft.isNotBlank())
                    Submission(id, target, draft)
                } else null
                result[target] = Session(draft, pending)
            }
            require(input.read() == -1); result.toMap()
        }
    }
}
