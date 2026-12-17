package carry

import android.os.Process
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** The speech calls, so a test can stand in for whisper. */
interface Whisper { fun lang(pcm: FloatArray): String; fun text(pcm: FloatArray, lang: String): String; fun drop(on: Boolean) {} }

/**
 * Reads speech while the owner is still talking, so little is left to do when they stop. The language is settled during
 * the sentence; every short pause starts reading what was said so far; if that is already a whole command, listening ends.
 * Speech after the pause makes that reading worthless, and it is thrown away. All speech calls run on one thread.
 * Captions come from drafts: readings of the sentence so far. A draft gives way at once to a reading that counts.
 */
class Reader {
    private val thread = Executors.newSingleThreadExecutor { Thread({ runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }; it.run() }, "carry-speech") }
    fun <T> queue(f: () -> T): Future<T> = thread.submit<T> { f() }
    fun close() { thread.shutdown() }

    /** One command. [fixed]: "ko", "en", or "auto". [said]: the words so far, for the caption; null for no captions and no drafts. [complete]: is this text a whole direct command? */
    inner class Session(private val whisper: Whisper, private val fixed: String, private val said: ((String) -> Unit)? = null, private val complete: (String) -> Boolean) {
        @Volatile private var drafting = false
        private var drafted = -DRAFT                   // how much speech the last draft had
        @Volatile private var turn = 0                 // counts the readings that matter; a draft from before is dropped
        @Volatile private var lang: String? = fixed.takeIf { it != "auto" }
        @Volatile private var wanted = 0L
        @Volatile private var over = false
        @Volatile private var done: Pair<Long, String>? = null
        private var asked: Pair<Long, Future<*>>? = null
        /** Null when it could not be told; then it is asked again with more speech. */
        private fun settle(pcm: FloatArray) = lang ?: whisper.lang(pcm).takeIf { it.isNotEmpty() }?.also { lang = it }
        /** Shows [t] unless the command ended or [now] no longer holds. */
        private fun show(t: String, now: () -> Boolean) = synchronized(this) { if (!over && t.isNotEmpty() && now()) said?.invoke(t) }
        /** Enough speech to tell the language. */
        fun voice(pcm: FloatArray) { if (lang == null) queue { if (!over) settle(pcm) } }
        /** The sentence so far, while the owner talks; [voiced] frames of it are speech. Skipped without captions, before the language is known, and while anything else is being read. */
        fun draft(voiced: Int, pcm: () -> FloatArray) {
            val l = lang; if (said == null || l == null || drafting || voiced - drafted < DRAFT || asked?.second?.isDone == false) return
            drafting = true; drafted = voiced; val mine = turn; val a = pcm()
            queue { try { whisper.drop(false); if (turn == mine) { val t = Reflex.clean(whisper.text(a, l)); show(t) { turn == mine } } } finally { drafting = false } }
        }
        /** A pause after speech that ended at [end]. Not [sure]: so little speech that its language counts for this reading only. */
        fun pause(pcm: FloatArray, end: Long, sure: Boolean = true) {
            wanted = end; turn++; whisper.drop(true)
            asked = end to queue { whisper.drop(false); if (!over && wanted == end) { val l = (if (sure) settle(pcm) else lang ?: whisper.lang(pcm)).orEmpty().ifEmpty { "en" }; val t = Reflex.clean(whisper.text(pcm, l)); if (!over && wanted == end) { done = end to t; show(t) { wanted == end } } } }
        }
        /** The speech that ended at [end] is a whole command already. */
        fun enough(end: Long) = done?.let { it.first == end && complete(it.second) } == true
        /** Waits for the text of everything up to [end]. Empty after [cancel]. */
        fun text(pcm: FloatArray, end: Long): String {
            if (asked?.first != end) pause(pcm, end)
            asked!!.second.get()
            return done?.takeIf { it.first == end }?.second.orEmpty()
        }
        /** Stopped, or no command came: nothing of it may be read on or shown in the next one. Any thread. */
        fun cancel() { synchronized(this) { over = true; turn++; wanted = -1 }; whisper.drop(true) }
    }
    companion object { private const val DRAFT = 30 }     // frames of new speech between two captions: 0.6 s
}
