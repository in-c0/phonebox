package carry

/** Strings cross as UTF-8 bytes. Speech calls run on [Reader]'s thread; model calls hold CarryService's brainLock, except [cancel], which gives up a load in progress when [h] is 0. */
object Native {
    init { System.loadLibrary("carry") }
    @JvmStatic external fun backends(dir: ByteArray): ByteArray
    @JvmStatic external fun load(model: ByteArray, mmproj: ByteArray, system: ByteArray, saved: ByteArray, gpu: Boolean, threads: Int, imageTokens: Int, result: Array<ByteArray?>): Long
    @JvmStatic external fun free(h: Long)
    @JvmStatic external fun cancel(h: Long)
    @JvmStatic external fun step(h: Long, user: ByteArray, rgb: ByteArray?, w: Int, ht: Int, prefill: ByteArray, maxTokens: Int, useCache: Boolean, result: Array<ByteArray?>): Boolean
    @JvmStatic external fun sttLoad(path: ByteArray): Long
    @JvmStatic external fun sttFree(h: Long)
    /** True gives up the speech call that is running, from any thread. Every call needs it false again. */
    @JvmStatic external fun sttDrop(on: Boolean)
    @JvmStatic external fun sttLang(h: Long, pcm: FloatArray, threads: Int): ByteArray
    @JvmStatic external fun stt(h: Long, pcm: FloatArray, lang: ByteArray, threads: Int): ByteArray
}
