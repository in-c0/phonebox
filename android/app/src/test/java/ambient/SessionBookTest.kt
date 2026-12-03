package ambient

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** JVM stand-in for AtomicSnapshotFile: temp + fsync + atomic rename, with fault injection. */
private class DiskFile(private val file: File) : SnapshotFile {
    var failWrite = false
    var writes = 0
    override fun read(): ByteArray? = if (file.exists()) file.readBytes() else null
    override fun write(bytes: ByteArray) {
        if (failWrite) error("injected write failure")
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.outputStream().use { it.write(bytes); it.fd.sync() }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        writes++
    }
}

private class PlainStore(val file: DiskFile) : SessionStore {
    override fun load() = file.read()
    override fun save(snapshot: ByteArray) = file.write(snapshot)
}

class SessionBookTest {
    private lateinit var dir: File
    private lateinit var key: SecretKey
    private lateinit var disk: DiskFile
    private lateinit var store: SessionStore

    @Before fun setUp() {
        dir = Files.createTempDirectory("ambient-test").toFile()
        key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        disk = DiskFile(File(dir, "sessions"))
        store = SealedSessionStore(disk, AesGcmSealer { key })
    }

    @After fun tearDown() { dir.deleteRecursively() }

    private fun SessionBook.say(target: String, text: String) { assertTrue(wake(target, true)); assertTrue(append(target, text)) }
    private fun SessionBook.send(target: String) = authorize(target, explicit = true, trustedSpeaker = true, echo = false)

    @Test fun handoffPersistsWithSubmissionButNeverBecomesAnEditableDraft() {
        val book = SessionBook(store)
        book.say("gpt", "current")
        val ask = book.authorize("gpt", explicit = true, trustedSpeaker = true, echo = false, handoff = "prior text")!!
        book.beginDispatch("gpt", ask.id)
        val recovered = SessionBook(store)
        assertEquals("prior text", recovered.pending("gpt")!!.handoff)
        assertFalse(disk.read()!!.toString(Charsets.UTF_8).contains("prior text"))
        assertTrue(recovered.rejected("gpt", ask.id))
        assertEquals("current", recovered.draft("gpt"))
        assertNull(recovered.pending("gpt"))
    }

    @Test fun wakeAndAuthorizeGates() {
        val b = SessionBook()
        assertFalse(b.wake("GPT", false)); assertFalse(b.wake(" ", true)); assertFalse(b.wake("x".repeat(129), true))
        b.say("GPT", "first")
        b.say("Claude", "second")
        assertFalse("inactive recipient must not receive dictation", b.append("GPT", "wrong"))
        assertNull(b.send("GPT"))
        assertNull(b.authorize("Claude", false, true, false))
        assertNull(b.authorize("Claude", true, false, false))
        assertNull("echo of AI/TV speech never authorizes", b.authorize("Claude", true, true, true))
        val c = b.send("Claude")!!
        assertEquals("second", c.text); assertEquals(Delivery.AUTHORIZED, c.state)
        assertEquals("repeat authorize returns the same id", c.id, b.send("Claude")!!.id)
        assertFalse("draft is frozen while a submission exists", b.append("Claude", "more"))
        assertTrue(b.wake("GPT", true))
        val g = b.send("GPT")!!
        assertNotEquals(g.id, c.id)
        assertEquals("first", b.draft("GPT"))
    }

    @Test fun emptyOrSilentDraftNeverSends() {
        val b = SessionBook()
        assertTrue(b.wake("GPT", true))
        assertFalse(b.append("GPT", "   "))
        assertNull(b.send("GPT"))
    }

    @Test fun receiverAckIsNotProviderAcceptance() {
        val b = SessionBook(store)
        b.say("GPT", "hello")
        val s = b.send("GPT")!!
        assertNotNull(b.beginDispatch("GPT", s.id))
        assertNull("no double dispatch", b.beginDispatch("GPT", s.id))
        assertTrue(b.received("GPT", s.id))
        assertEquals(Delivery.RECEIVED, b.pending("GPT")!!.state)
        assertEquals("receipt alone keeps it unresolved", 1, SessionBook(store).unresolved().size)
        assertFalse(b.received("GPT", "wrong"))
        assertTrue(b.accepted("GPT", s.id, providerConversation = "conv-1"))
        assertNull(b.pending("GPT")); assertEquals("", b.draft("GPT"))
        assertTrue(SessionBook(store).unresolved().isEmpty())
    }

    @Test fun crashAfterWriteAheadIsUncertainAndNeverResent() {
        var b = SessionBook(store)
        b.say("Claude", "maybe sent")
        val s = b.send("Claude")!!
        b.beginDispatch("Claude", s.id)!!
        // process dies here: transport may or may not have delivered
        b = SessionBook(store)
        val u = b.unresolved().single()
        assertEquals(s.id, u.id); assertEquals(Delivery.IN_FLIGHT, u.state)
        assertTrue(b.wake("Claude", true))
        assertNull("uncertain submission cannot be re-authorized", b.send("Claude"))
        assertNull(b.beginDispatch("Claude", s.id))
        assertFalse("uncertain submission cannot be cancelled silently", b.cancel("Claude"))
        assertFalse(b.reconcile("Claude", s.id, Reconciled.UNKNOWN))
        assertFalse(b.abandonUncertain("Claude", s.id, ownerConfirmed = false))
        assertTrue(b.reconcile("Claude", s.id, Reconciled.NOT_FOUND))
        assertEquals(Delivery.AUTHORIZED, b.pending("Claude")!!.state)
        assertNull("NOT_FOUND still needs a live authorization", b.beginDispatch("Claude", s.id))
        val again = b.send("Claude")!!
        assertEquals("same id lets the agent dedupe", s.id, again.id)
        assertNotNull(b.beginDispatch("Claude", s.id))
    }

    @Test fun recoveredAuthorizedNeedsLiveReauthorization() {
        var b = SessionBook(store)
        b.say("GPT", "draft")
        val s = b.send("GPT")!!
        b = SessionBook(store)
        assertEquals(Delivery.AUTHORIZED, b.unresolved().single().state)
        assertNull(b.beginDispatch("GPT", s.id))
        assertNull("microphone ownership not restored", b.active())
        assertTrue(b.wake("GPT", true))
        assertTrue("never-dispatched submission can be cancelled", b.cancel("GPT"))
        assertTrue(SessionBook(store).unresolved().isEmpty())
    }

    @Test fun rejectionReturnsTextToDraft() {
        val b = SessionBook(store)
        b.say("Meta", "please")
        val s = b.send("Meta")!!
        b.beginDispatch("Meta", s.id)
        assertTrue(b.rejected("Meta", s.id))
        assertNull(b.pending("Meta")); assertEquals("please", b.draft("Meta"))
        assertTrue(b.edit("Meta", "please, fixed"))
        assertEquals("please, fixed", SessionBook(store).draft("Meta"))
    }

    @Test fun newConversationByDefaultResumeOnRequest() {
        val b = SessionBook(store)
        b.say("GPT", "one")
        assertEquals(Conversation.New, b.send("GPT")!!.conversation)
        val id = b.pending("GPT")!!.id
        b.beginDispatch("GPT", id); b.accepted("GPT", id, "conv-42")
        assertTrue(b.wake("GPT", true))
        assertEquals(Conversation.New, b.conversation("GPT"))
        assertTrue(b.wake("GPT", true, resume = true))
        assertEquals(Conversation.Resume("conv-42"), b.conversation("GPT"))
        assertTrue(b.append("GPT", "two"))
        assertEquals(Conversation.Resume("conv-42"), SessionBook(store).let { it.wake("GPT", true); it.send("GPT")!!.conversation })
    }

    @Test fun storageFailureFailsClosed() {
        val b = SessionBook(store)
        b.say("GPT", "한국어 😀")
        disk.failWrite = true
        try { b.send("GPT"); fail("write failure must surface") } catch (_: IllegalStateException) {}
        assertFalse(b.wake("GPT", true)); assertNull(b.active())
        assertTrue(b.unresolved().isEmpty())
        disk.failWrite = false
        val r = SessionBook(store)
        assertEquals("한국어 😀", r.draft("GPT"))
        assertTrue(r.unresolved().isEmpty())
    }

    @Test fun snapshotIsEncryptedAndTamperEvident() {
        val b = SessionBook(store)
        b.say("GPT", "secret plan 비밀")
        val raw = File(dir, "sessions").readBytes()
        assertFalse(String(raw, Charsets.ISO_8859_1).contains("secret plan"))
        assertFalse(String(raw, Charsets.UTF_8).contains("비밀"))
        val bad = raw.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        File(dir, "sessions").writeBytes(bad)
        assertTrue(runCatching { SessionBook(store) }.isFailure)
        File(dir, "sessions").writeBytes(raw.copyOf(raw.size - 5))
        assertTrue(runCatching { SessionBook(store) }.isFailure)
        val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        File(dir, "sessions").writeBytes(raw)
        assertTrue(runCatching { SessionBook(SealedSessionStore(disk, AesGcmSealer { otherKey })) }.isFailure)
        assertEquals("secret plan 비밀", SessionBook(store).draft("GPT"))
    }

    @Test fun sealerRoundTripUsesFreshIv() {
        val sealer = AesGcmSealer { key }
        val a = sealer.seal(byteArrayOf(1, 2, 3)); val c = sealer.seal(byteArrayOf(1, 2, 3))
        assertFalse(a.contentEquals(c))
        assertArrayEquals(byteArrayOf(1, 2, 3), sealer.open(a))
    }

    @Test fun boundsAreEnforced() {
        val b = SessionBook()
        assertTrue(b.wake("GPT", true))
        assertFalse(b.append("GPT", "x".repeat(SessionBook.MAX_DRAFT + 1)))
        assertTrue(b.append("GPT", "가".repeat(SessionBook.MAX_DRAFT)))
        for (i in 1 until SessionBook.MAX_SESSIONS) assertTrue(b.wake("a$i", true))
        assertFalse("session count bounded", b.wake("overflow", true))
    }

    @Test fun maxSizeKoreanDraftSurvivesDisk() {
        val b = SessionBook(store)
        b.say("GPT", "😀".repeat(SessionBook.MAX_DRAFT / 2))
        assertEquals(SessionBook.MAX_DRAFT, SessionBook(store).draft("GPT")!!.length)
    }

    @Test fun v1SnapshotMigratesPendingAsUncertain() {
        val id = UUID.randomUUID().toString()
        val v1 = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { o ->
                o.writeInt(1); o.writeInt(2)
                o.writeUTF("GPT"); o.writeUTF("kept"); o.writeBoolean(false)
                o.writeUTF("Claude"); o.writeUTF("sent?"); o.writeBoolean(true); o.writeUTF(id)
            }
        }.toByteArray()
        val plain = PlainStore(disk).also { it.save(v1) }
        val b = SessionBook(plain)
        assertEquals("kept", b.draft("GPT"))
        val u = b.unresolved().single()
        assertEquals(id, u.id); assertEquals(Delivery.IN_FLIGHT, u.state)
        plain.save(byteArrayOf(1, 2))
        assertTrue(runCatching { SessionBook(plain) }.isFailure)
    }
}
