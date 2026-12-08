package com.sableshield.app

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Agent C — per-call transcript storage.
 *
 * Every final chunk is appended to an append-only file the moment it
 * arrives, so a crash or kill mid-call still leaves all chunks up to
 * that point on disk. SharedPreferences is NOT used for the transcript
 * (it is wrong for a growing log); it only keeps the small "last
 * report" summary the service already wrote.
 *
 * Layout (app-private filesDir, no backup, never leaves the phone):
 *   transcripts/<callId>.txt   — one line per final chunk:
 *       HH:mm:ss | SCAM | <chunk text>
 *       HH:mm:ss | SAFE | <chunk text>
 *   transcripts/<callId>.json  — metadata, written at call start and
 *       rewritten (atomically, temp + rename) at call end:
 *       { callId, startedAtMs, number, lang, endedAtMs,
 *         finalType ("scam"/"safe"), finalScore, chunkCount,
 *         scamChunkCount }
 *
 * A call whose .json has no endedAtMs was interrupted (crash / kill /
 * service stopped without finalising) — its .txt is still complete up
 * to the last flushed chunk, and the list UI shows it as INTERRUPTED.
 *
 * PRIVACY NOTE: this deliberately stores transcripts on-device. The
 * app's launch copy ("nothing is recorded or stored", policy checkbox
 * in strings.xml, manifest comment) says the opposite — that wording
 * must be updated by the product owner before this ships, or storage
 * must be put behind an explicit opt-in. This file does NOT change
 * that wording on its own.
 */
object CallTranscriptStore {

    const val DIR_NAME = "transcripts"

    data class CallMeta(
        val callId: String,
        val startedAtMs: Long,
        val number: String?,
        val lang: String,
        var endedAtMs: Long? = null,
        var finalType: String? = null,
        var finalScore: String? = null,
        var chunkCount: Int = 0,
        var scamChunkCount: Int = 0
    )

    data class TranscriptLine(
        val timeLabel: String,
        val flag: String, // "SCAM" or "SAFE"
        val text: String
    )

    data class SavedCall(
        val meta: CallMeta,
        val transcriptFile: File,
        val metaFile: File
    )

    fun newCallId(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    fun timeLabel(timeMs: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timeMs))

    private fun dir(context: Context): File =
        File(context.filesDir, DIR_NAME).apply { if (!exists()) mkdirs() }

    fun transcriptFile(context: Context, callId: String): File =
        File(dir(context), "$callId.txt")

    fun metaFile(context: Context, callId: String): File =
        File(dir(context), "$callId.json")

    /** Call start: create the metadata record (and the empty .txt). */
    fun startCall(context: Context, callId: String, number: String?, lang: String): CallMeta {
        val meta = CallMeta(
            callId = callId,
            startedAtMs = System.currentTimeMillis(),
            number = number,
            lang = lang
        )
        writeMeta(context, meta)
        try {
            transcriptFile(context, callId).createNewFile()
        } catch (ignored: Exception) {
        }
        return meta
    }

    /**
     * Append one final chunk. Synchronous + fsync, called from the
     * recogniser thread (never the main thread). Returns the line that
     * was written, or null if the write failed.
     */
    fun appendChunk(
        context: Context,
        callId: String,
        text: String,
        flag: String
    ): TranscriptLine? {
        val line = TranscriptLine(timeLabel(System.currentTimeMillis()), flag, text)
        // Plain "HH:mm:ss | FLAG | text" — no brackets, so readLines can
        // split on " | " with limit 3 and a "|" inside the spoken text
        // stays part of the text.
        val raw = "${line.timeLabel} | ${line.flag} | ${line.text}\n"
        return try {
            val file = transcriptFile(context, callId)
            java.io.FileOutputStream(file, /* append = */ true).use { fos ->
                fos.write(raw.toByteArray(Charsets.UTF_8))
                fos.fd.sync()
            }
            line
        } catch (ignored: Exception) {
            null
        }
    }

    /** Call end: stamp end time + final verdict and rewrite the metadata. */
    fun finalizeCall(context: Context, meta: CallMeta) {
        writeMeta(context, meta)
    }

    private fun writeMeta(context: Context, meta: CallMeta) {
        try {
            val json = JSONObject().apply {
                put("callId", meta.callId)
                put("startedAtMs", meta.startedAtMs)
                put("number", meta.number ?: JSONObject.NULL)
                put("lang", meta.lang)
                if (meta.endedAtMs != null) put("endedAtMs", meta.endedAtMs!!)
                if (meta.finalType != null) put("finalType", meta.finalType!!)
                if (meta.finalScore != null) put("finalScore", meta.finalScore!!)
                put("chunkCount", meta.chunkCount)
                put("scamChunkCount", meta.scamChunkCount)
            }
            val target = metaFile(context, meta.callId)
            val tmp = File(target.parent, "${target.name}.tmp")
            tmp.writeText(json.toString())
            // Atomic-ish: readers never see a half-written .json.
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        } catch (ignored: Exception) {
        }
    }

    fun readMeta(context: Context, callId: String): CallMeta? {
        return try {
            val file = metaFile(context, callId)
            if (!file.exists()) return null
            val json = JSONObject(file.readText())
            CallMeta(
                callId = json.optString("callId", callId),
                startedAtMs = json.optLong("startedAtMs", file.lastModified()),
                number = if (json.isNull("number")) null else json.optString("number"),
                lang = json.optString("lang", ""),
                endedAtMs = if (json.has("endedAtMs")) json.optLong("endedAtMs") else null,
                finalType = if (json.has("finalType")) json.optString("finalType") else null,
                finalScore = if (json.has("finalScore")) json.optString("finalScore") else null,
                chunkCount = json.optInt("chunkCount", 0),
                scamChunkCount = json.optInt("scamChunkCount", 0)
            )
        } catch (ignored: Exception) {
            null
        }
    }

    /** All lines of one saved call, in arrival order. */
    fun readLines(context: Context, callId: String): List<TranscriptLine> {
        val file = transcriptFile(context, callId)
        if (!file.exists()) return emptyList()
        return try {
            file.readLines(Charsets.UTF_8).mapNotNull { raw ->
                // Format: HH:mm:ss | FLAG | text  (split with limit 3,
                // so a "|" inside the spoken text stays part of it).
                val parts = raw.split(" | ", limit = 3)
                if (parts.size < 3) return@mapNotNull null
                TranscriptLine(parts[0].trim(), parts[1].trim(), parts[2])
            }
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    /** All saved calls, newest first. Orphan .txt files (no .json, e.g. a
     * crash between file creation and the first metadata write) are
     * listed with a synthetic record so no transcript is ever hidden. */
    fun listCalls(context: Context): List<SavedCall> {
        val d = dir(context)
        val metas = mutableMapOf<String, CallMeta>()
        d.listFiles()?.forEach { file ->
            if (file.name.endsWith(".json")) {
                readMeta(context, file.nameWithoutExtension)?.let { metas[it.callId] = it }
            }
        }
        val calls = mutableListOf<SavedCall>()
        d.listFiles()?.forEach { file ->
            if (file.name.endsWith(".txt")) {
                val callId = file.nameWithoutExtension
                val meta = metas[callId] ?: CallMeta(
                    callId = callId,
                    startedAtMs = file.lastModified(),
                    number = null,
                    lang = ""
                )
                calls.add(SavedCall(meta, file, metaFile(context, callId)))
            }
        }
        // Metadata with no .txt yet (call started, no speech yet).
        metas.values.forEach { meta ->
            if (calls.none { it.meta.callId == meta.callId }) {
                calls.add(
                    SavedCall(meta, transcriptFile(context, meta.callId), metaFile(context, meta.callId))
                )
            }
        }
        return calls.sortedByDescending { it.meta.startedAtMs }
    }
}
