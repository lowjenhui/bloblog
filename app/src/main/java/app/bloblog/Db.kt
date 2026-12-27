package app.bloblog

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.YearMonth
import java.time.ZoneId
import java.util.UUID

data class Reading(val id: Long, val takenAt: Long, val weightCentiKg: Int, val personId: Long?, val written: Boolean, val hcId: String = "reading-$id")
data class Person(val id: Long, val name: String, val isMe: Boolean, val order: Int)

class Db(context: Context) : SQLiteOpenHelper(context.applicationContext, "bloblog.db", null, 3) {
    private val app = context.applicationContext

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE reading (id INTEGER PRIMARY KEY, taken_at INTEGER NOT NULL, " +
                "weight_centi INTEGER NOT NULL, scale_id TEXT NOT NULL, raw_hex TEXT NOT NULL, " +
                "person_id INTEGER, hc_written INTEGER NOT NULL DEFAULT 0, hc_id TEXT)"
        )
        db.execSQL(PERSON_TABLE)
        db.execSQL(LAST_CAPTURE_TABLE)
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) {
            db.execSQL(PERSON_TABLE)
            db.execSQL("ALTER TABLE reading ADD COLUMN person_id INTEGER")
            db.execSQL("ALTER TABLE reading ADD COLUMN hc_written INTEGER NOT NULL DEFAULT 0")
        }
        if (old < 3) {
            db.execSQL("ALTER TABLE reading ADD COLUMN hc_id TEXT") // null: a legacy "reading-<row id>"
            db.execSQL(LAST_CAPTURE_TABLE)
        }
    }

    /** Saves [p] if it is a new weigh-in (spec rule 2). Returns the new reading id, or null if not saved. */
    @Synchronized
    fun saveIfNew(p: ScalePacket, nowMs: Long, raw: ByteArray): Long? {
        // Kept apart from the readings, so deleting a weigh-in doesn't let its late packets save it again.
        // Empty only just after an upgrade or install: the newest reading stands in.
        val last = lastCapture() ?: latest(1).firstOrNull()?.let { it.takenAt to it.weightCentiKg }
        if (!p.shouldSave(last, nowMs)) return null
        val db = writableDatabase
        db.beginTransaction()
        try {
            val id = db.insertOrThrow("reading", null, ContentValues().apply {
                put("taken_at", nowMs)
                put("weight_centi", p.weightCentiKg)
                put("scale_id", p.scaleId)
                put("raw_hex", raw.joinToString(" ") { "%02x".format(it) })
                put("hc_id", "reading-${UUID.randomUUID()}") // row ids repeat after a reinstall
            })
            db.execSQL("INSERT OR REPLACE INTO last_capture VALUES (1, ?, ?)", arrayOf(nowMs, p.weightCentiKg))
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
        }
    }

    private fun lastCapture(): Pair<Long, Int>? =
        readableDatabase.rawQuery("SELECT taken_at, weight_centi FROM last_capture", null)
            .use { if (it.moveToFirst()) it.getLong(0) to it.getInt(1) else null }

    private fun readings(where: String = "", vararg args: Any, limit: Int? = null): List<Reading> =
        readableDatabase.rawQuery(
            "SELECT id, taken_at, weight_centi, person_id, hc_written, hc_id FROM reading $where ORDER BY taken_at DESC" +
                if (limit != null) " LIMIT $limit" else "", // limit is an Int, never user text
            args.map { it.toString() }.toTypedArray()
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    add(Reading(id, c.getLong(1), c.getInt(2), if (c.isNull(3)) null else c.getLong(3), c.getInt(4) == 1, c.getString(5) ?: "reading-$id"))
                }
            }
        }

    fun latest(limit: Int = 500) = readings(limit = limit)

    fun reading(id: Long) = readings("WHERE id = ?", id).firstOrNull()

    fun people(): List<Person> =
        readableDatabase.rawQuery("SELECT id, name, is_me FROM person ORDER BY id", null).use { c ->
            buildList { while (c.moveToNext()) add(Person(c.getLong(0), c.getString(1), c.getInt(2) == 1, c.position)) }
        }

    fun updatePerson(id: Long, name: String, startWeightCenti: Int) {
        writableDatabase.execSQL("UPDATE person SET name = ?, start_weight_centi = ? WHERE id = ?", arrayOf(name, startWeightCenti, id))
    }

    fun startWeight(personId: Long): Int =
        readableDatabase.rawQuery("SELECT start_weight_centi FROM person WHERE id = ?", arrayOf(personId.toString()))
            .use { it.moveToFirst(); it.getInt(0) }

    /** Readings in [fromMs, toMs), oldest first. */
    fun readingsFor(personId: Long, fromMs: Long, toMs: Long) =
        readings("WHERE person_id = ? AND taken_at >= ? AND taken_at < ?", personId, fromMs, toMs).reversed()

    fun historyMonth(personId: Long, month: YearMonth, zone: ZoneId): List<Reading> {
        fun ms(m: YearMonth) = m.atDay(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return readings("WHERE (person_id = ? OR person_id IS NULL) AND taken_at >= ? AND taken_at < ?",
            personId, ms(month), ms(month.plusMonths(1)))
    }

    fun months(personId: Long, zone: ZoneId): List<YearMonth> =
        readings("WHERE person_id = ? OR person_id IS NULL", personId)
            .map { YearMonth.from(java.time.Instant.ofEpochMilli(it.takenAt).atZone(zone)) }.distinct().sorted()

    /** Each reading's scale ID and raw advertisement, for the CSV file. */
    fun captured(): Map<Long, Pair<String, String>> =
        readableDatabase.rawQuery("SELECT id, scale_id, raw_hex FROM reading", null)
            .use { c -> buildMap { while (c.moveToNext()) put(c.getLong(0), c.getString(1) to c.getString(2)) } }

    fun scaleIds(): List<String> =
        readableDatabase.rawQuery("SELECT DISTINCT scale_id FROM reading", null)
            .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /** When the last weigh-in was caught, even if deleted since; the newest reading stands in just after an upgrade. */
    fun lastCaughtAt(): Long? = lastCapture()?.first ?: latest(1).firstOrNull()?.takenAt

    fun unassigned() = readings("WHERE person_id IS NULL").reversed()

    fun me() = people().firstOrNull { it.isMe }

    fun addPerson(name: String, startWeightCenti: Int, isMe: Boolean): Long =
        writableDatabase.insertOrThrow("person", null, ContentValues().apply {
            put("name", name)
            put("start_weight_centi", startWeightCenti)
            put("is_me", if (isMe) 1 else 0)
        })

    /** Each person's reference weight at [atMs]: 7-day average, else latest assigned reading, else starting weight (spec §7.1). */
    fun refs(atMs: Long, mode: PeopleMode): Map<Long, Int> =
        readableDatabase.rawQuery(
            "SELECT p.id, COALESCE(" +
                "(SELECT CAST(ROUND(AVG(weight_centi)) AS INTEGER) FROM reading r " +
                "WHERE r.person_id = p.id AND r.taken_at > ? AND r.taken_at <= ?), " +
                "(SELECT weight_centi FROM reading r WHERE r.person_id = p.id AND r.taken_at <= ? ORDER BY r.taken_at DESC LIMIT 1), " +
                "p.start_weight_centi) FROM person p" + if (mode == PeopleMode.SOLO) " WHERE p.is_me = 1" else "",
            arrayOf((atMs - 7 * 86_400_000L).toString(), atMs.toString(), atMs.toString())
        ).use { c -> buildMap { while (c.moveToNext()) put(c.getLong(0), c.getInt(1)) } }

    /** After a person is added: gives them the unassigned readings that now match them (spec §7.3). Returns the count. */
    fun backfill(newPersonId: Long): Int {
        var n = 0
        for (r in readings("WHERE person_id IS NULL").reversed()) {
            if (assign(r.weightCentiKg, refs(r.takenAt, PeopleMode.DUO)) == newPersonId) { setPerson(r.id, newPersonId); Notifications.cancel(app, r.id); n++ }
        }
        return n
    }

    fun setPerson(readingId: Long, personId: Long?) {
        writableDatabase.execSQL("UPDATE reading SET person_id = ? WHERE id = ?", arrayOf(personId, readingId))
    }

    fun markWritten(readingId: Long, written: Boolean) {
        writableDatabase.execSQL("UPDATE reading SET hc_written = ? WHERE id = ?", arrayOf(if (written) 1 else 0, readingId))
    }

    /** For a restored record whose ID is unknown: it counts as unsent, under a new ID. */
    fun replaceUnknownHcId(readingId: Long) {
        writableDatabase.execSQL("UPDATE reading SET hc_id = ?, hc_written = 0 WHERE id = ?", arrayOf("reading-${UUID.randomUUID()}", readingId))
    }

    fun delete(readingId: Long) {
        writableDatabase.delete("reading", "id = ?", arrayOf(readingId.toString()))
    }

    fun pendingForMe(): List<Reading> {
        val me = me() ?: return emptyList()
        return readings("WHERE person_id = ? AND hc_written = 0", me.id)
    }

    companion object {
        @Volatile private var shared: Db? = null

        fun get(context: Context): Db = shared ?: synchronized(this) {
            shared ?: Db(context.applicationContext).also { shared = it }
        }

        /** Tests delete the database file; drop the shared handle so the next [get] reopens it. */
        @androidx.annotation.VisibleForTesting
        fun resetForTests() = synchronized(this) { shared?.close(); shared = null }

        private const val PERSON_TABLE = "CREATE TABLE person (id INTEGER PRIMARY KEY, name TEXT NOT NULL, " +
            "start_weight_centi INTEGER NOT NULL, is_me INTEGER NOT NULL)"
        private const val LAST_CAPTURE_TABLE = "CREATE TABLE last_capture (id INTEGER PRIMARY KEY, " +
            "taken_at INTEGER NOT NULL, weight_centi INTEGER NOT NULL)"
    }
}
