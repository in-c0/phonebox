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

    /** One command. [fixed]: "ko", "en", or "auto". [said]: the words so far, for the caption. [complete]: is this text a whole direct command? */
    inner class Session(private val whisper: Whisper, private val fixed: String, private val said: (String) -> Unit = {}, private val complete: (String) -> Boolean) {
        @Volatile private var drafting = false
        @Volatile private var turn = 0                 // counts the readings that matter; a draft from before is dropped
        @Volatile private var lang: String? = fixed.takeIf { it != "auto" }
        @Volatile private var wanted = 0L
        @Volatile private var done: Pair<Long, String>? = null
        private var asked: Pair<Long, Future<*>>? = null
        /** Enough speech to tell the language. */
        fun voice(pcm: FloatArray) { if (lang == null) queue { if (lang == null) lang = whisper.lang(pcm) } }
        /** The sentence so far, while the owner talks. Skipped while anything else is being read. */
        fun draft(pcm: FloatArray) {
            val l = lang ?: return; if (drafting || asked?.second?.isDone == false) return
            drafting = true; val mine = turn
            queue { try { whisper.drop(false); if (turn == mine) { val t = Reflex.clean(whisper.text(pcm, l)); if (turn == mine && t.isNotEmpty()) said(t) } } finally { drafting = false } }
        }
        /** A pause after speech that ended at [end]. */
        fun pause(pcm: FloatArray, end: Long) {
            wanted = end; turn++; whisper.drop(true)
            asked = end to queue { whisper.drop(false); if (wanted == end) { val l = lang ?: whisper.lang(pcm).also { lang = it }; val t = Reflex.clean(whisper.text(pcm, l)); if (wanted == end) { done = end to t; if (t.isNotEmpty()) said(t) } } }
        }
        /** The speech that ended at [end] is a whole command already. */
        fun enough(end: Long) = done?.let { it.first == end && complete(it.second) } == true
        /** Waits for the text of everything up to [end]. */
        fun text(pcm: FloatArray, end: Long): String {
            if (asked?.first != end) pause(pcm, end)
            asked!!.second.get()
            return done!!.second
        }
    }
}
