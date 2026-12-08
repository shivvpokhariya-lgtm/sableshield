package com.sableshield.app

/**
 * Thin JNI binding to the Cactus engine (cactus.h 4.1.0) in libshruti_jni.so.
 *
 * The engine keeps GLOBAL state and is not thread-safe: only one stream may
 * run at a time and only one thread may call into it. Every call here is
 * therefore synchronised on [lock] — the app must never call these functions
 * directly; go through [ShrutiRecognizer], which owns the single record
 * thread that talks to the engine.
 *
 * All functions return the engine's JSON string on success, or null on
 * failure, with the reason in [lastError] (from cactus_last_error()).
 * The stream JSON is {"text", "words", "pending", "language", "received",
 * "pass_ms"} — see shruti_jni.cpp for the exact contract, verified against
 * the real 4.1.0 engine.
 */
internal object CactusBridge {

    private val lock = Any()

    init {
        System.loadLibrary("shruti_jni")
    }

    /** Loads the model file at [modelPath] into the engine. Returns 0 on success, < 0 on failure. */
    fun load(modelPath: String): Int = synchronized(lock) { nativeLoad(modelPath) }

    /** Worker threads for the decoder. The Shruti model card says 2 on phones. */
    fun setThreads(threads: Int) = synchronized(lock) { nativeSetThreads(threads) }

    /**
     * Feeds one chunk of 16 kHz mono float32 PCM ([-1, 1]) into the live
     * stream. [language] is "en"/"hi" or null (auto-detect); [keywords] is
     * one bias term per line, or null. Returns the chunk's JSON, or null.
     */
    fun streamProcess(pcm: FloatArray, language: String?, keywords: String?): String? =
        synchronized(lock) { nativeStreamProcess(pcm, language, keywords) }

    /** Ends the stream and returns the tail JSON (last committed text), or null. */
    fun streamStop(): String? = synchronized(lock) { nativeStreamStop() }

    /** One-shot transcription of a whole clip (used by the first-run self-test). */
    fun transcribe(pcm: FloatArray, language: String?, keywords: String?, wordTimestamps: Boolean): String? =
        synchronized(lock) { nativeTranscribe(pcm, language, keywords, wordTimestamps) }

    fun lastError(): String = synchronized(lock) { nativeLastError() }

    private external fun nativeLoad(modelPath: String): Int
    private external fun nativeSetThreads(threads: Int)
    private external fun nativeStreamProcess(pcm: FloatArray, language: String?, keywords: String?): String?
    private external fun nativeStreamStop(): String?
    private external fun nativeTranscribe(
        pcm: FloatArray, language: String?, keywords: String?, wordTimestamps: Boolean
    ): String?
    private external fun nativeLastError(): String
}
