package carry

/** Strings cross as UTF-8 bytes. Speech calls run on the command thread; model calls hold CarryService's brainLock, except [cancel]. */
object Native {
    init { System.loadLibrary("carry") }
    @JvmStatic external fun backends(dir: ByteArray): ByteArray
    @JvmStatic external fun load(model: ByteArray, mmproj: ByteArray, system: ByteArray, gpu: Boolean, threads: Int, imageTokens: Int, result: Array<ByteArray?>): Long
    @JvmStatic external fun free(h: Long)
    @JvmStatic external fun cancel(h: Long)
    @JvmStatic external fun step(h: Long, user: ByteArray, rgb: ByteArray?, w: Int, ht: Int, prefill: ByteArray, maxTokens: Int, useCache: Boolean, result: Array<ByteArray?>): Boolean
    @JvmStatic external fun sttLoad(path: ByteArray): Long
    @JvmStatic external fun sttFree(h: Long)
    @JvmStatic external fun stt(h: Long, pcm: FloatArray, lang: ByteArray, threads: Int): ByteArray
}
