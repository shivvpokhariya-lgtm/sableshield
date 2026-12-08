package com.sableshield.app

import android.content.Context
import org.json.JSONObject

/**
 * Live speech recognition with Shruti (Udgam Labs) on the native Cactus
 * engine. One model, shruti.cact (29.5 MB),
 * hears Hindi, English and Hinglish together, offline, with no key and no
 * server. Hindi comes out in Devanagari, English words stay in English,
 * exactly the mix ScamEngine's three rule sets expect.
 *
 * This is the interface the rest of the app relies on:
 *
 *   val rec = ShrutiRecognizer(context, language)   // "en", "hi", or null = auto-detect
 *   if (!rec.load()) { /* rec.loadError names the failure */ return }
 *   rec.startStream(listener)                        // begins the live session
 *   rec.processChunk(pcm16, count)                   // ~1 second of mic audio at a time
 *   rec.stopStream()                                 // tail text, then the session ends
 *   rec.close()                                      // no-op today; the engine has no unload
 *
 * [Listener.onPartial] fires with the engine's unconfirmed tail ("pending")
 * as speech arrives — live text for the status line. [Listener.onFinal]
 * fires with each committed piece of text ("text"); those pieces join with
 * a space into the full transcript, and the caller (MicListenService) feeds
 * each one to ScamEngine exactly as the old engine's finals were.
 *
 * Language: null (auto-detect) is the default and scores the same as
 * setting it on Hindi, Hinglish and US English. "en" is passed through
 * only for speech that is entirely English with an Indian accent, which
 * detection often mistakes for Hindi; "hi" forces Hindi. This follows the
 * Shruti model card, which is also why the app's Auto mode passes null.
 *
 * Keywords: a small bias list of the words ScamEngine scores on
 * (OTP / account / bank / ...). The model card suggests keywords for terms
 * the model must not miss, and our own test heard "OTP" as "tp" without
 * them. The list is deliberately short — biasing is a recall aid, not a
 * guarantee — and it is one constant so the phone test can A/B it.
 *
 * Everything runs on-device. No audio leaves the phone, no network is
 * used, no key or secret exists anywhere in this file.
 */
class ShrutiRecognizer(
    context: Context,
    language: String?
) {

    interface Listener {
        /** Live, unconfirmed text — replace the previous partial with this. */
        fun onPartial(text: String)

        /** Committed text — append to the transcript and analyse it. */
        fun onFinal(text: String)

        /** A decode chunk failed (the stream keeps going — a bad second must never end a call). */
        fun onError(message: String)
    }

    companion object {
        /** 16 kHz mono, the only sample rate the engine takes. */
        const val SAMPLE_RATE = 16000

        /** One chunk per second of audio — the engine's own streaming size. */
        const val CHUNK_SAMPLES = SAMPLE_RATE

        /** Decoder threads on a phone (Shruti model card). */
        const val THREADS = 2

        /**
         * Words the decoder is biased towards hearing. Newline-joined, as
         * the engine's own wrapper passes them. Keep this short: every word
         * here is one ScamEngine scores on, so a biased mis-hearing can
         * raise a flag on a safe call. The phone test should compare with
         * this list empty before trusting it.
         */
        const val KEYWORDS = "OTP\naccount\nbank\npassword\nPIN\nCVV\nUPI\nKYC"

        // The engine is global-state: one model per process. Loading the same
        // file twice is harmless but wasteful, so remember what is loaded
        // process-wide, not per instance.
        // (Merged here 2026-12-08: a second companion object does not compile.)
        var loadedPath: String? = null
    }

    /** Human-readable reason the last [load] failed, or "" when it worked. */
    var loadError: String = ""
        private set

    private val appContext = context.applicationContext

    /** "en" / "hi" for the engine, or null when the caller wants auto-detect. */
    private val engineLanguage: String? = when (language) {
        ModelDownloader.LANG_EN -> "en"
        ModelDownloader.LANG_HI -> "hi"
        else -> null // LANG_AUTO and anything else: let the model detect it
    }

    private var listener: Listener? = null
    private var streaming = false
    private var lastPending: String = ""

    // Reused across chunks so the record loop allocates nothing per second.
    private val floatChunk = FloatArray(CHUNK_SAMPLES)
    private var floatUsed = 0

    /**
     * Loads shruti.cact into the engine (once per process). Returns false
     * when the model file is missing/corrupt or the engine refuses it, in
     * which case [loadError] names the failure — the caller must broadcast
     * it, never silently stop.
     */
    fun load(): Boolean {
        loadError = ""
        val modelFile = ModelDownloader.modelFile(appContext)
        val problems = ModelDownloader.verifyModel(appContext)
        if (problems.isNotEmpty()) {
            loadError = "Shruti model (${modelFile.name}): ${problems.joinToString("; ")}"
            return false
        }
        if (loadedPath == modelFile.absolutePath) return true
        return try {
            CactusBridge.setThreads(THREADS)
            val code = CactusBridge.load(modelFile.absolutePath)
            if (code < 0) {
                loadError = "Shruti model failed to load (${CactusBridge.lastError()})"
                false
            } else {
                loadedPath = modelFile.absolutePath
                true
            }
        } catch (e: UnsatisfiedLinkError) {
            loadError = "Speech engine library missing (${e.message}) — the app was built without the native engine."
            false
        } catch (e: Exception) {
            loadError = "Shruti model failed to load (${e.message})"
            false
        }
    }

    /**
     * Starts a live stream. Must be called after [load]. Returns false when
     * a stream is already running (the engine allows exactly one).
     */
    fun startStream(listener: Listener): Boolean {
        if (streaming) return false
        this.listener = listener
        streaming = true
        lastPending = ""
        floatUsed = 0
        return true
    }

    /**
     * Feeds raw 16-bit mono mic samples (16 kHz) into the stream. Samples
     * are buffered until a full second is ready, then decoded in one call —
     * the engine's streaming size. May be called with any count, any number
     * of times; leftover samples carry over to the next call.
     *
     * Throws nothing: a failed chunk is reported once through [loadError]
     * and the stream keeps going, so one bad second never kills a call.
     */
    fun processChunk(pcm16: ShortArray, count: Int) {
        if (!streaming) return
        var offset = 0
        while (offset < count) {
            val room = CHUNK_SAMPLES - floatUsed
            val take = minOf(room, count - offset)
            var i = 0
            while (i < take) {
                floatChunk[floatUsed + i] = pcm16[offset + i] / 32768f
                i++
            }
            floatUsed += take
            offset += take
            if (floatUsed == CHUNK_SAMPLES) {
                floatUsed = 0
                feedOneSecond(floatChunk)
            }
        }
    }

    /** Decodes one full second and fires the listener for what it committed. */
    private fun feedOneSecond(floats: FloatArray) {
        val json = try {
            CactusBridge.streamProcess(floats, engineLanguage, KEYWORDS)
        } catch (e: Exception) {
            null
        }
        if (json == null) {
            // One bad chunk must not end the call. Report it; the service
            // shows it once and keeps listening.
            listener?.onError("Speech decode failed (${CactusBridge.lastError()})")
            return
        }
        handleStreamJson(json)
    }

    /**
     * Ends the stream and returns the tail text (last committed words, or
     * "" when there are none). The caller feeds a non-empty tail to
     * ScamEngine exactly like any other final. Safe to call twice.
     */
    fun stopStream(): String {
        if (!streaming) return ""
        streaming = false
        // Flush a partial second of audio first: the caller held the mic
        // open for less than a second after the last full chunk.
        if (floatUsed > 0) {
            val tail = FloatArray(floatUsed)
            floatChunk.copyInto(tail, 0, 0, floatUsed)
            floatUsed = 0
            feedOneSecond(tail)
        }
        val json = try {
            CactusBridge.streamStop()
        } catch (e: Exception) {
            null
        }
        listener = null
        if (json == null) return ""
        return try {
            JSONObject(json).optString("text", "")
        } catch (e: Exception) {
            ""
        }
    }

    /** Ends the stream without returning the tail. The engine itself has no unload. */
    fun close() {
        if (streaming) stopStream()
        listener = null
    }

    /** Parses one stream JSON object: "text" is final, "pending" is live. */
    private fun handleStreamJson(json: String) {
        val obj = try {
            JSONObject(json)
        } catch (e: Exception) {
            return
        }
        val text = obj.optString("text", "")
        if (text.isNotEmpty()) {
            listener?.onFinal(text)
        }
        val pending = obj.optString("pending", "")
        if (pending.isNotEmpty() && pending != lastPending) {
            lastPending = pending
            listener?.onPartial(pending)
        }
    }
}
