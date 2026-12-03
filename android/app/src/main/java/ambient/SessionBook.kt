package ambient

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

/** Store must atomically replace the entire snapshot or throw. Single writer only. */
interface SessionStore {
    fun load(): ByteArray?
    fun save(snapshot: ByteArray)
}

/**
 * Delivery lifecycle of one explicitly authorized voice message.
 *
 *  AUTHORIZED  persisted, never handed to a transport. Safe to dispatch, but only after a live
 *              authorization in this process (a recovered one must be re-authorized by voice/tap).
 *  IN_FLIGHT   written *before* the transport call (write-ahead). Outcome unknown: may or may not
 *              have reached the agent or the provider. Never resent automatically.
 *  RECEIVED    the desktop agent acknowledged receipt of this id. Says nothing about the provider.
 *  ACCEPTED    the agent verified the provider accepted the message (terminal; session cleared).
 *  REJECTED    agent/provider definitively refused; text goes back to the draft for editing.
 */
enum class Delivery { AUTHORIZED, IN_FLIGHT, RECEIVED, ACCEPTED, REJECTED }

/** How a submission addresses the assistant: a fresh chat, or continue a known conversation. */
sealed class Conversation {
    object New : Conversation()
    data class Resume(val id: String) : Conversation()
}

/** What a verified reconciliation query (agent → provider) found for an uncertain submission. */
enum class Reconciled { ACCEPTED, NOT_FOUND, UNKNOWN }

class SessionBook(private val store: SessionStore? = null) {
    data class Submission(
        val id: String,
        val recipient: String,
        val text: String,
        val conversation: Conversation,
        val state: Delivery,
        val handoff: String = "",
    )

    private data class Session(
        val draft: String = "",
        val conversation: Conversation = Conversation.New,
        val lastConversation: String? = null,
        val pending: Submission? = null,
    )

    private var sessions: Map<String, Session> = store?.load()?.let(::decode) ?: emptyMap()
    private var active: String? = null // microphone ownership is never restored from disk
    private var failed = false
    private val liveAuthorized = HashSet<String>() // ids authorized in this process only

    private fun persist(next: Map<String, Session>) {
        check(!failed) { "Storage uncertain; reopen before continuing" }
        try {
            store?.save(encode(next))
        } catch (e: Exception) {
            failed = true; active = null; liveAuthorized.clear(); throw e
        }
        sessions = next
    }

    private fun put(target: String, s: Session) = persist(sessions + (target to s))

    /** A verified wake word made [target] the single active recipient. [resume] = continue last chat. */
    @Synchronized fun wake(target: String, verified: Boolean, resume: Boolean = false): Boolean {
        if (failed || !verified || !validTarget(target)) return false
        val s = sessions[target]
        if (s == null) {
            if (sessions.size >= MAX_SESSIONS) return false
            put(target, Session())
        }
        val cur = sessions.getValue(target)
        if (cur.pending == null && cur.draft.isEmpty()) {
            val want = if (resume && cur.lastConversation != null) Conversation.Resume(cur.lastConversation) else Conversation.New
            if (want != cur.conversation) put(target, cur.copy(conversation = want))
        }
        active = target
        return true
    }

    @Synchronized fun sleep() { active = null }
    @Synchronized fun active(): String? = active

    @Synchronized fun append(target: String, text: String): Boolean {
        val s = sessions[target] ?: return false
        if (failed || active != target || s.pending != null || text.isBlank()) return false
        val draft = listOf(s.draft, text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
        if (draft.length > MAX_DRAFT) return false
        put(target, s.copy(draft = draft)); return true
    }

    /** Replace the draft wholesale (on-screen edit). */
    @Synchronized fun edit(target: String, text: String): Boolean {
        val s = sessions[target] ?: return false
        if (failed || active != target || s.pending != null || text.length > MAX_DRAFT) return false
        put(target, s.copy(draft = text.trim())); return true
    }

    /**
     * Explicit, isolated send command from the trusted owner, not echoed AI/TV audio.
     * Also re-authorizes a recovered AUTHORIZED submission (same id, so the agent can dedupe).
     */
    @Synchronized fun authorize(target: String, explicit: Boolean, trustedSpeaker: Boolean, echo: Boolean, handoff: String = ""): Submission? {
        val s = sessions[target] ?: return null
        if (failed || active != target || !explicit || !trustedSpeaker || echo) return null
        val p = s.pending
        if (p != null) {
            if (p.state != Delivery.AUTHORIZED) return null
            liveAuthorized += p.id; return p
        }
        if (s.draft.isBlank() || handoff.length > MAX_HANDOFF) return null
        // A handoff is a fresh provider conversation, even if the target kept an older draft.
        val conversation = if (handoff.isNotEmpty()) Conversation.New else s.conversation
        val sub = Submission(UUID.randomUUID().toString(), target, s.draft, conversation, Delivery.AUTHORIZED, handoff)
        put(target, s.copy(pending = sub))
        liveAuthorized += sub.id
        return sub
    }

    /** Write-ahead: call immediately before handing [id] to the transport. Null = do not send. */
    @Synchronized fun beginDispatch(target: String, id: String): Submission? {
        val s = sessions[target] ?: return null
        val p = s.pending ?: return null
        if (failed || p.id != id || p.state != Delivery.AUTHORIZED || id !in liveAuthorized) return null
        val next = p.copy(state = Delivery.IN_FLIGHT)
        put(target, s.copy(pending = next))
        liveAuthorized -= id
        return next
    }

    /** Desktop agent confirmed receipt of [id]. Provider outcome still unknown. */
    @Synchronized fun received(target: String, id: String): Boolean =
        transition(target, id, setOf(Delivery.IN_FLIGHT)) { it.copy(pending = it.pending!!.copy(state = Delivery.RECEIVED)) }

    /** Agent verified provider acceptance. [providerConversation] enables later resume. */
    @Synchronized fun accepted(target: String, id: String, providerConversation: String? = null): Boolean =
        transition(target, id, setOf(Delivery.IN_FLIGHT, Delivery.RECEIVED)) {
            val keep = providerConversation?.takeIf { c -> c.isNotBlank() && c.length <= MAX_ID } ?: it.lastConversation
            Session(lastConversation = keep)
        }

    /** Definitive refusal: text returns to the draft, visible and editable, nothing resent. */
    @Synchronized fun rejected(target: String, id: String): Boolean =
        transition(target, id, setOf(Delivery.IN_FLIGHT, Delivery.RECEIVED)) { it.copy(pending = null) }

    /**
     * Apply a *verified* lookup for an uncertain submission. NOT_FOUND only returns it to
     * AUTHORIZED; sending it again still needs a fresh live authorization.
     */
    @Synchronized fun reconcile(target: String, id: String, outcome: Reconciled, providerConversation: String? = null): Boolean =
        when (outcome) {
            Reconciled.UNKNOWN -> false
            Reconciled.ACCEPTED -> accepted(target, id, providerConversation)
            Reconciled.NOT_FOUND -> transition(target, id, setOf(Delivery.IN_FLIGHT, Delivery.RECEIVED)) {
                it.copy(pending = it.pending!!.copy(state = Delivery.AUTHORIZED))
            }
        }

    /** Cancel a draft or an AUTHORIZED-but-never-dispatched submission. */
    @Synchronized fun cancel(target: String): Boolean {
        val s = sessions[target] ?: return false
        if (failed || active != target) return false
        val p = s.pending
        if (p != null && p.state != Delivery.AUTHORIZED) return false
        p?.let { liveAuthorized -= it.id }
        put(target, Session(lastConversation = s.lastConversation)); return true
    }

    /** Owner explicitly gives up tracking an uncertain submission (it may still have been delivered). */
    @Synchronized fun abandonUncertain(target: String, id: String, ownerConfirmed: Boolean): Boolean {
        if (!ownerConfirmed) return false
        return transition(target, id, setOf(Delivery.IN_FLIGHT, Delivery.RECEIVED)) { Session(lastConversation = it.lastConversation) }
    }

    @Synchronized fun draft(target: String): String? = sessions[target]?.draft
    @Synchronized fun pending(target: String): Submission? = sessions[target]?.pending
    @Synchronized fun conversation(target: String): Conversation? = sessions[target]?.conversation

    /** For reconciliation UI only: never dispatch these automatically. */
    @Synchronized fun unresolved(): List<Submission> = sessions.values.mapNotNull { it.pending }

    private inline fun transition(target: String, id: String, from: Set<Delivery>, f: (Session) -> Session): Boolean {
        val s = sessions[target] ?: return false
        val p = s.pending ?: return false
        if (failed || p.id != id || p.state !in from) return false
        put(target, f(s)); return true
    }

    companion object {
        const val MAX_SESSIONS = 64
        const val MAX_DRAFT = 20_000 // chars; 3 bytes each worst case stays under writeUTF's 65535
        const val MAX_ID = 128
        const val MAX_HANDOFF = 3_000
        private const val VERSION = 3

        fun validTarget(t: String) = t.isNotBlank() && t.length <= MAX_ID

        private fun encode(state: Map<String, Session>): ByteArray {
            require(state.size <= MAX_SESSIONS)
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeInt(VERSION); out.writeInt(state.size)
                for ((target, s) in state) {
                    out.writeUTF(target); out.writeUTF(s.draft)
                    writeConversation(out, s.conversation)
                    out.writeBoolean(s.lastConversation != null); s.lastConversation?.let(out::writeUTF)
                    val p = s.pending
                    out.writeBoolean(p != null)
                    if (p != null) {
                        out.writeUTF(p.id); out.writeUTF(p.text); writeConversation(out, p.conversation); out.writeByte(p.state.ordinal); out.writeUTF(p.handoff)
                    }
                }
            }
            return bytes.toByteArray()
        }

        private fun writeConversation(out: DataOutputStream, c: Conversation) = when (c) {
            Conversation.New -> out.writeBoolean(false)
            is Conversation.Resume -> { out.writeBoolean(true); out.writeUTF(c.id) }
        }

        private fun readConversation(input: DataInputStream): Conversation =
            if (input.readBoolean()) Conversation.Resume(input.readUTF().also { require(validTarget(it)) }) else Conversation.New

        private fun decode(bytes: ByteArray): Map<String, Session> {
            require(bytes.size <= 9_000_000)
            return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                val version = input.readInt()
                require(version in 1..VERSION) { "unknown snapshot version $version" }
                val count = input.readInt(); require(count in 0..256)
                val result = LinkedHashMap<String, Session>()
                repeat(count) {
                    val target = input.readUTF(); val draft = input.readUTF()
                    require(validTarget(target) && target !in result && draft.length <= MAX_DRAFT)
                    result[target] = if (version == 1) {
                        // v1 could not tell "never sent" from "maybe sent": treat as uncertain.
                        val pending = if (input.readBoolean()) {
                            val id = input.readUTF(); UUID.fromString(id); require(draft.isNotBlank())
                            Submission(id, target, draft, Conversation.New, Delivery.IN_FLIGHT)
                        } else null
                        Session(draft, pending = pending)
                    } else {
                        val conversation = readConversation(input)
                        val last = if (input.readBoolean()) input.readUTF().also { require(validTarget(it)) } else null
                        val pending = if (input.readBoolean()) {
                            val id = input.readUTF(); UUID.fromString(id)
                            val text = input.readUTF(); require(text.isNotBlank() && text.length <= MAX_DRAFT)
                            val conv = readConversation(input)
                            val st = input.readUnsignedByte(); require(st < Delivery.values().size)
                            val state = Delivery.values()[st]
                            require(state != Delivery.ACCEPTED && state != Delivery.REJECTED) // terminal states are never stored
                            val handoff = if (version >= 3) input.readUTF() else ""
                            require(handoff.length <= MAX_HANDOFF && (handoff.isEmpty() || conv == Conversation.New))
                            Submission(id, target, text, conv, state, handoff)
                        } else null
                        Session(draft, conversation, last, pending)
                    }
                }
                require(input.read() == -1)
                require(result.size <= MAX_SESSIONS)
                result
            }
        }
    }
}
