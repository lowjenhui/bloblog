package app.bloblog

import android.content.ContentValues
import android.database.Cursor

enum class NapEnd { STOPPED, LIMIT, INTERRUPTED }

/** A nap or a clip that is both people's, in place of a person's id. */
const val BOTH = 0L

/** [end] is null while recording. */
data class Nap(val id: Long, val who: Long, val startedAt: Long, val endedAt: Long, val snoreMs: Long, val blockedMs: Long,
               val end: NapEnd?, val clipsDeleted: Int, val clipsSkipped: Int)

/** [marked]: the kind is wrong. [who] is null until labelled. [file] is relative to the app's files folder. */
data class SnoreClip(val id: Long, val napId: Long, val at: Long, val file: String, val kind: ClipKind,
                     val score: Float, val loudness: Float, val marked: Boolean, val who: Long?)

private fun <T> Db.rows(sql: String, vararg args: Any, row: (Cursor) -> T): List<T> =
    readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray())
        .use { c -> buildList { while (c.moveToNext()) add(row(c)) } }

/** [who] is a person's id, or [BOTH]. */
fun Db.startNap(who: Long, at: Long): Long =
    writableDatabase.insertOrThrow("nap", null, ContentValues().apply {
        put("who", who)
        put("started_at", at)
        put("ended_at", at)
    })

/** The clips keep their labels. */
fun Db.setNapWho(id: Long, who: Long) {
    writableDatabase.execSQL("UPDATE nap SET who = ? WHERE id = ?", arrayOf(who, id))
}

fun Db.labelClip(id: Long, who: Long?) {
    writableDatabase.execSQL("UPDATE snore_clip SET who = ? WHERE id = ?", arrayOf(who, id))
}

/** The end comes from the sound heard: the phone's clock may have changed since the start. */
fun Db.updateNap(id: Long, heardMs: Long, snoreMs: Long, blockedMs: Long, end: NapEnd?) {
    writableDatabase.execSQL("UPDATE nap SET ended_at = started_at + ?, snore_ms = ?, blocked_ms = ?, end_reason = ? WHERE id = ?",
        arrayOf(heardMs, snoreMs, blockedMs, end?.name, id))
}

/** Newest first. */
fun Db.naps(): List<Nap> = rows(
    "SELECT id, who, started_at, ended_at, snore_ms, blocked_ms, end_reason, clips_deleted, clips_skipped FROM nap ORDER BY started_at DESC, id DESC"
) {
    Nap(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4), it.getLong(5),
        it.getString(6)?.let(NapEnd::valueOf), it.getInt(7), it.getInt(8))
}

/** Oldest first. */
fun Db.clips(napId: Long): List<SnoreClip> = rows(
    "SELECT id, nap_id, at, file, kind, score, loudness, mark, who FROM snore_clip WHERE nap_id = ? ORDER BY at, id", napId
) {
    SnoreClip(it.getLong(0), it.getLong(1), it.getLong(2), it.getString(3), ClipKind.valueOf(it.getString(4)),
        it.getFloat(5), it.getFloat(6), it.getInt(7) == 1, if (it.isNull(8)) null else it.getLong(8))
}

fun Db.markClip(id: Long, marked: Boolean) {
    writableDatabase.execSQL("UPDATE snore_clip SET mark = ? WHERE id = ?", arrayOf(if (marked) 1 else 0, id))
}

/** Ends every unfinished nap but [runningId], at what was last saved. Returns those too short to keep, for the caller to delete. */
fun Db.closeInterruptedNaps(runningId: Long?): List<Long> = synchronized(this) {
    val db = writableDatabase
    db.beginTransaction()
    try {
        val cut = naps().filter { it.end == null && it.id != runningId }
        for (nap in cut) db.execSQL("UPDATE nap SET end_reason = ? WHERE id = ?", arrayOf(NapEnd.INTERRUPTED.name, nap.id))
        db.setTransactionSuccessful()
        cut.filter { it.endedAt - it.startedAt < SnoreRules.MIN_NAP_MS }.map { it.id }
    } finally {
        db.endTransaction()
    }
}
