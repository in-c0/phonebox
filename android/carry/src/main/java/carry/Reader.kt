package carry

import android.os.Process
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** The speech calls, so a test can stand in for whisper. */
interface Whisper { fun lang(pcm: FloatArray): String; fun text(pcm: FloatArray, lang: String): String }

/**
 * Reads speech while the owner is still talking, so little is left to do when they stop. The language is settled during
 * the sentence; every short pause starts reading what was said so far; if that is already a whole command, listening ends.
 * Speech after the pause makes that reading worthless, and it is thrown away. All speech calls run on one thread.
 */
class Reader {
    private val thread = Executors.newSingleThreadExecutor { Thread({ runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY) }; it.run() }, "carry-speech") }
    fun <T> queue(f: () -> T): Future<T> = thread.submit<T> { f() }
    fun close() { thread.shutdown() }

    /** One command. [fixed]: "ko", "en", or "auto". [complete]: is this text a whole direct command? */
    inner class Session(private val whisper: Whisper, private val fixed: String, private val complete: (String) -> Boolean) {
        @Volatile private var lang: String? = fixed.takeIf { it != "auto" }
        @Volatile private var wanted = 0L
        @Volatile private var done: Pair<Long, String>? = null
        private var asked: Pair<Long, Future<*>>? = null
        /** Enough speech to tell the language. */
        fun voice(pcm: FloatArray) { if (lang == null) queue { if (lang == null) lang = whisper.lang(pcm) } }
        /** A pause after speech that ended at [end]. */
        fun pause(pcm: FloatArray, end: Long) {
            wanted = end
            asked = end to queue { if (wanted == end) { val l = lang ?: whisper.lang(pcm).also { lang = it }; done = end to Reflex.clean(whisper.text(pcm, l)) } }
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
