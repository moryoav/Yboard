package com.yboard.keyboard.local

/** JNI boundary. Model state is accessed only by LocalQwen's serial worker. */
internal object QwenNative {
    init { System.loadLibrary("yboard_qwen") }
    external fun load(path: String, threads: Int, adapter: String? = null): Long
    external fun close(handle: Long)
    external fun cancel(): Long
    external fun clear(handle: Long)
    external fun prepare(handle: Long, context: String, generation: Long)
    /** [scores] sets the word limit. [punctuation] optionally receives comma and period log probabilities. */
    external fun predict(handle: Long, context: String, prefix: String, generation: Long, scores: DoubleArray,
                         punctuation: DoubleArray?): Array<String>
    /** Optional timing buffer receives context preparation and candidate scoring, in milliseconds. */
    external fun score(handle: Long, context: String, words: Array<String>, generation: Long, timings: LongArray?): DoubleArray
}
