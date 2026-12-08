package com.sableshield.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * The voice model, bundled with the app — no download, ever.
 *
 * Shruti Hindi (Udgam Labs, Apache-2.0): one 29.5 MB file, shruti.cact,
 * that hears Hindi, English and Hinglish together, offline, in the native
 * Cactus engine. Source: https://huggingface.co/udgamlabs/Shruti
 * (Shruti Hindi, released 19 October 2026; SHA-256 below, checked against
 * the project's published SHA256SUMS). Engine: Cactus 4.1.0
 * (Cactus-Compute/cactus, Apache-2.0).
 *
 * This replaces the old downloader, and with it the old failure mode:
 * the old models were fetched over the network and unzipped on the phone, so
 * an interrupted download left a partial folder that passed the "is it
 * there?" check and then threw ENOENT on the first missing file at load
 * time. There is nothing to download or unzip any more — the model ships
 * inside the APK (assets/shruti.cact) and is copied once to the app's
 * private files dir, verified by size and SHA-256. First run works with
 * no network at all.
 *
 * The language constants are kept because MainActivity, CallStateReceiver
 * and MicListenService all pass a language around. They no longer select
 * a model file — there is only one — they select the language HINT given
 * to the engine (see ShrutiRecognizer): "en" forces English, "hi" forces
 * Hindi, "auto" lets the model detect the language, which is what it does
 * best on Hindi and Hinglish.
 */
object ModelDownloader {

    const val LANG_EN = "en"
    const val LANG_HI = "hi"
    // Auto: one model, language detected per chunk.
    const val LANG_AUTO = "auto"

    /** The model as it ships in the APK. */
    const val MODEL_ASSET = "shruti.cact"

    /** The installed copy, in the app's private files dir. */
    const val MODEL_FILE_NAME = "shruti.cact"

    /** Exact bytes of the released shruti.cact (29,546,527). */
    const val MODEL_SIZE_BYTES = 29_546_527L

    /** SHA-256 of the released shruti.cact, from udgamlabs/shruti SHA256SUMS. */
    const val MODEL_SHA256 = "b189e954aaed4a9fd41acbad3ac05e486381e96325b22a4c695b9ea5153d7065"

    /** Where the model lives after install. */
    fun modelFile(context: Context): File = File(context.filesDir, MODEL_FILE_NAME)

    private fun tempFile(context: Context): File = File(context.filesDir, "$MODEL_FILE_NAME.tmp")

    /** True when the installed model exists and has exactly the released size. */
    fun isReady(context: Context): Boolean {
        val f = modelFile(context)
        return f.isFile && f.length() == MODEL_SIZE_BYTES
    }

    /**
     * The old name, kept so MainActivity and CallStateReceiver compile
     * unchanged. [lang] is ignored: one model covers English, Hindi and
     * Hinglish, so readiness does not depend on the language.
     */
    fun isDownloaded(context: Context, lang: String): Boolean = isReady(context)

    /**
     * First-run self-test. Returns the problems with the installed model,
     * each naming the file — empty means the model is good. Checks, in
     * order: the file exists, it has exactly the released size, its
     * SHA-256 matches the released file. A corrupt install is reported by
     * name here and at load time, never silently skipped.
     */
    fun verifyModel(context: Context): List<String> {
        val problems = mutableListOf<String>()
        val f = modelFile(context)
        if (!f.isFile) {
            problems.add("$MODEL_FILE_NAME is missing (expected in app files, ${MODEL_SIZE_BYTES} bytes)")
            return problems
        }
        if (f.length() != MODEL_SIZE_BYTES) {
            problems.add(
                "$MODEL_FILE_NAME is ${f.length()} bytes, expected $MODEL_SIZE_BYTES " +
                    "(incomplete copy — reinstall it from the app)"
            )
            return problems
        }
        val actual = sha256Hex(f)
        if (actual == null) {
            problems.add("$MODEL_FILE_NAME could not be read for verification")
        } else if (!actual.equals(MODEL_SHA256, ignoreCase = true)) {
            problems.add(
                "$MODEL_FILE_NAME checksum mismatch (expected ${MODEL_SHA256.take(12)}…, " +
                    "got ${actual.take(12)}…) — the file is corrupt, reinstall it from the app"
            )
        }
        return problems
    }

    private fun sha256Hex(file: File): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1024 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Installs the bundled model: copies assets/shruti.cact to a temp
     * file, verifies size + SHA-256, then swaps it into place. Any failure
     * leaves the previous install untouched and deletes the temp file.
     * Callbacks run on the main thread. [lang] is ignored (one model).
     */
    fun installBundled(
        context: Context,
        lang: String,
        onDone: (Boolean, String) -> Unit
    ) {
        val appContext = context.applicationContext
        if (isReady(appContext) && verifyModel(appContext).isEmpty()) {
            onDone(true, "Model ready — bundled with the app, no download needed.")
            return
        }
        Thread {
            val main = Handler(Looper.getMainLooper())
            fun done(ok: Boolean, msg: String) = main.post { onDone(ok, msg) }
            val tmp = tempFile(appContext)
            try {
                if (tmp.exists()) tmp.delete()
                appContext.assets.open(MODEL_ASSET).use { input ->
                    FileOutputStream(tmp).use { out -> input.copyTo(out) }
                }
                if (tmp.length() != MODEL_SIZE_BYTES) {
                    tmp.delete()
                    done(false, "Bundled model is incomplete (${tmp.length()} of $MODEL_SIZE_BYTES bytes) — reinstall the app.")
                    return@Thread
                }
                val actual = sha256Hex(tmp)
                if (actual == null || !actual.equals(MODEL_SHA256, ignoreCase = true)) {
                    tmp.delete()
                    done(false, "Bundled model failed its checksum — reinstall the app.")
                    return@Thread
                }
                val final = modelFile(appContext)
                if (final.exists()) final.delete()
                if (!tmp.renameTo(final)) {
                    tmp.copyTo(final, overwrite = true)
                    tmp.delete()
                }
                done(true, "Model ready — bundled with the app, no download needed.")
            } catch (e: Exception) {
                try { tmp.delete() } catch (ignored: Exception) { }
                done(false, "Bundled model not available (${e.javaClass.simpleName}: ${e.message}) — reinstall the app.")
            }
        }.start()
    }

    /**
     * Kept so MainActivity's Download button compiles unchanged. There is
     * no network download any more — this installs the bundled model and
     * reports progress as 100 on success. The button's label should read
     * "Set up voice model", not "Download".
     */
    fun download(
        context: Context,
        lang: String,
        onProgress: (Int) -> Unit,
        onDone: (Boolean, String) -> Unit
    ) {
        installBundled(context, lang) { ok, msg ->
            if (ok) onProgress(100)
            onDone(ok, msg)
        }
    }
}
