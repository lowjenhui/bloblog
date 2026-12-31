package app.bloblog

import android.content.ContentValues
import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val HEADER = 44

/**
 * The snore clips: WAV files under files/snores, one row each. Deleting goes through here, so files go with their rows.
 * The recording thread and the screens each have their own, so they share one lock.
 */
class ClipStore(
    context: Context,
    private val db: Db,
    private val limitBytes: Long = SnoreRules.MAX_CLIP_BYTES,
    private val freeBytes: () -> Long = context.applicationContext.filesDir.let { dir -> { dir.usableSpace } },
) {
    private val root = context.applicationContext.filesDir

    /** Returns the new clip's id, or null if it wasn't saved. */
    fun save(napId: Long, startedAt: Long, spec: ClipSpec, pcm: ShortArray): Long? = synchronized(LOCK) {
        try {
            if (db.naps().none { it.id == napId }) return null // deleted while this clip was on its way
            if (freeBytes() < SnoreRules.MIN_FREE_BYTES) {
                db.writableDatabase.execSQL("UPDATE nap SET clips_skipped = clips_skipped + 1 WHERE id = ?", arrayOf(napId))
                return null
            }
            val id = add(napId, startedAt, spec, pcm)
            trim(keep = id)
            id
        } catch (e: Exception) { // recording carries on without this clip
            Log.w("Bloblog", "Clip not saved", e)
            null
        }
    }

    /** For a clip a louder sound replaced: not counted as deleted. */
    fun remove(clipId: Long): Unit = synchronized(LOCK) {
        val path = db.readableDatabase.rawQuery("SELECT file FROM snore_clip WHERE id = ?", arrayOf(clipId.toString()))
            .use { if (it.moveToFirst()) it.getString(0) else null } ?: return
        db.writableDatabase.delete("snore_clip", "id = ?", arrayOf(clipId.toString()))
        File(root, path).delete()
    }

    fun deleteNap(napId: Long): Unit = synchronized(LOCK) {
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            // Together: SQLite reuses the newest row's id, and the next nap would inherit the clips.
            w.delete("snore_clip", "nap_id = ?", arrayOf(napId.toString()))
            w.delete("nap", "id = ?", arrayOf(napId.toString()))
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        File(root, folder(napId)).deleteRecursively()
    }

    /** Null if the file is gone. */
    fun read(clip: SnoreClip): ShortArray? {
        val bytes = try {
            File(root, clip.file).readBytes()
        } catch (e: IOException) {
            return null
        }
        if (bytes.size < HEADER) return null
        val samples = ByteBuffer.wrap(bytes, HEADER, bytes.size - HEADER).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(samples.remaining()).also { samples.get(it) }
    }

    private fun folder(napId: Long) = "snores/$napId"

    /** The file first, whole or not at all, then its row. */
    private fun add(napId: Long, startedAt: Long, spec: ClipSpec, pcm: ShortArray): Long {
        val path = "${folder(napId)}/${spec.from}.wav"
        val file = File(root, path)
        val tmp = File(root, "$path.tmp")
        var written = false
        try {
            file.parentFile!!.mkdirs()
            tmp.writeBytes(wav(pcm))
            if (!tmp.renameTo(file)) throw IOException("Could not rename $tmp")
            written = true
            return db.writableDatabase.insertOrThrow("snore_clip", null, ContentValues().apply {
                put("nap_id", napId)
                put("at", startedAt + spec.from * 1000 / SnoreRules.SAMPLE_RATE)
                put("file", path)
                put("kind", spec.kind.name)
                put("score", spec.score)
                put("loudness", spec.loudness)
            })
        } catch (e: Exception) {
            if (written) file.delete()
            throw e
        } finally {
            tmp.delete() // already gone if renamed
        }
    }

    /** Deletes the oldest clips until the total is under the limit, never the one just saved. */
    private fun trim(keep: Long) {
        class Row(val id: Long, val napId: Long, val file: File)
        val rows = db.readableDatabase.rawQuery("SELECT id, nap_id, file FROM snore_clip ORDER BY at, id", null)
            .use { c -> buildList { while (c.moveToNext()) add(Row(c.getLong(0), c.getLong(1), File(root, c.getString(2)))) } }
        var total = rows.sumOf { it.file.length() }
        for (row in rows) {
            if (total < limitBytes) break
            if (row.id == keep) continue
            val w = db.writableDatabase
            w.beginTransaction()
            try {
                w.delete("snore_clip", "id = ?", arrayOf(row.id.toString()))
                w.execSQL("UPDATE nap SET clips_deleted = clips_deleted + 1 WHERE id = ?", arrayOf(row.napId))
                w.setTransactionSuccessful()
            } finally {
                w.endTransaction()
            }
            total -= row.file.length()
            row.file.delete()
        }
    }

    /** 16-bit mono with the standard 44-byte header. */
    private fun wav(pcm: ShortArray): ByteArray {
        val data = pcm.size * 2
        val b = ByteBuffer.allocate(HEADER + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(HEADER - 8 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1) // PCM, mono
        b.putInt(SnoreRules.SAMPLE_RATE).putInt(SnoreRules.SAMPLE_RATE * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        pcm.forEach { b.putShort(it) }
        return b.array()
    }

    private companion object {
        val LOCK = Any()
    }
}
