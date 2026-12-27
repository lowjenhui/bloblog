package app.bloblog

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** One weigh-in from a file. [hcId] is null if the file doesn't say. */
data class CsvRow(val takenAt: Long, val centi: Int, val person: String, val sent: Boolean, val scaleId: String, val rawHex: String, val hcId: String?,
                  val tags: List<String> = emptyList(), val note: String? = null)

/** What a restore adds: [counts] are per person, owner first, the unnamed (null) last. */
data class RestoreSummary(val added: Int, val skipped: Int, val counts: List<Pair<String?, Int>>, val newPerson: String?)

private const val MAX_BYTES = 20 * 1024 * 1024

/** The file as text. Throws IllegalArgumentException if it is too big or not UTF-8. */
internal fun readCsv(resolver: ContentResolver, uri: Uri): String = resolver.openInputStream(uri)!!.use { input ->
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(chunk)
        if (n < 0) break
        require(out.size() + n <= MAX_BYTES) { "too big" }
        out.write(chunk, 0, n)
    }
    // Strict: a file re-saved in another encoding would otherwise bring back garbled names.
    try { out.toByteArray().decodeToString(throwOnInvalidSequence = true) }
    catch (e: CharacterCodingException) { throw IllegalArgumentException(e) }
}

/** RFC 4180 records; rows with nothing in them (a spreadsheet's ",,,,") are dropped. */
private fun records(text: String): List<List<String>> {
    val out = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false // inside quotes
    var closed = false // the field's closing quote has passed
    fun endField() { row.add(field.toString()); field.clear(); closed = false }
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (quoted) {
            if (c != '"') field.append(c)
            else if (text.getOrNull(i + 1) == '"') { field.append('"'); i++ }
            else { quoted = false; closed = true }
        } else when {
            c == ',' -> endField()
            c == '\r' || c == '\n' -> {
                endField(); out.add(row); row = mutableListOf()
                if (c == '\r' && text.getOrNull(i + 1) == '\n') i++
            }
            c == '"' && field.isEmpty() && !closed -> quoted = true
            else -> { require(c != '"' && !closed) { "stray quote" }; field.append(c) }
        }
        i++
    }
    require(!quoted) { "unclosed quote" }
    if (row.isNotEmpty() || field.isNotEmpty() || closed) { endField(); out.add(row) }
    return out.filter { r -> r.any { it.isNotBlank() } }
}

private val REQUIRED = listOf("date", "time", "weight_kg", "person", "in_health_connect")
private val DECIMAL = Regex("[0-9]+(\\.[0-9]+)?")

/** Reads a downloaded file, old or new. Anything unexpected rejects the whole file: nothing is guessed. */
fun parseWeighIns(text: String, zone: ZoneId): List<CsvRow> = try {
    val records = records(text.removePrefix("\uFEFF"))
    require(records.isNotEmpty()) { "empty file" }
    val head = records[0].map { it.trim() }
    require(head.containsAll(REQUIRED) && head.filter { it.isNotEmpty() }.let { it.size == it.distinct().size }) { "header" }
    val time = DateTimeFormatter.ofPattern("HH:mm")
    records.drop(1).map { r ->
        require(r.size == head.size) { "columns" } // a cut-off row has too few
        fun cell(name: String) = head.indexOf(name).let { if (it < 0) "" else r[it].trim() }
        val local = LocalDate.parse(cell("date")).atTime(LocalTime.parse(cell("time"), time))
        val takenAt = cell("taken_at").let { if (it.isEmpty()) local.atZone(zone).toInstant().toEpochMilli() else it.toLong() }
        require(takenAt > 0) { "taken_at" }
        val kg = cell("weight_kg")
        require(DECIMAL.matches(kg)) { "weight" }
        val centi = kg.toBigDecimal().movePointRight(2).intValueExact() // throws on a third decimal
        require(centi in 1..65535) { "weight" }
        val sent = cell("in_health_connect")
        require(sent == "yes" || sent == "no") { "in_health_connect" }
        val tags = cell("tags").split(';').map { it.trim() }.filter { it.isNotEmpty() }
        require(tags.all { it.length <= TAG_MAX }) { "tag" }
        val note = cell("note")
        require(note.length <= NOTE_MAX) { "note" }
        CsvRow(takenAt, centi, cell("person"), sent == "yes", cell("scale_id"), cell("raw_hex"), cell("health_connect_id").ifEmpty { null },
            tags, note.ifEmpty { null })
    }
} catch (e: IllegalArgumentException) {
    throw e
} catch (e: RuntimeException) { // bad dates and numbers
    throw IllegalArgumentException(e)
}

private const val OWNER = 0
private const val SECOND = 1

/** [add] pairs each new row with OWNER, SECOND or null (unassigned). */
private class Plan(val add: List<Pair<CsvRow, Int?>>, val summary: RestoreSummary, val ownerId: Long, val secondId: Long?, val newStartCenti: Int)

/** The restore rules, shared by the preview and the restore. */
private fun Db.plan(rows: List<CsvRow>): Plan {
    fun key(name: String) = name.lowercase(Locale.ROOT)
    // Already here: the same weight in the same minute (old files only know the minute).
    fun same(takenAt: Long, centi: Int) = takenAt / 60_000 to centi
    val seen = latest(Int.MAX_VALUE).mapTo(HashSet()) { same(it.takenAt, it.weightCentiKg) }
    val added = rows.filter { seen.add(same(it.takenAt, it.centi)) }

    val people = people()
    val owner = people.first { it.isMe }
    val second = people.firstOrNull { !it.isMe }
    val byName = rows.filter { it.person.isNotEmpty() }.groupBy { key(it.person) } // in file order
    val addedNames = added.mapTo(HashSet()) { key(it.person) }

    val slots = HashMap<String, Int>()
    if (second != null) slots[key(second.name)] = SECOND
    slots[key(owner.name)] = OWNER
    // A fresh install may spell the owner differently: only the owner's weigh-ins go to Health Connect.
    if (key(owner.name) !in byName) byName.filterKeys { it !in slots }
        .mapValues { (_, l) -> l.count { it.sent } }.filterValues { it > 0 }
        .maxByOrNull { it.value }?.let { slots[it.key] = OWNER }
    // Only someone with a weigh-in to add, so "nothing new" never creates a person.
    val newKey = if (second != null) null else byName.keys.filter { it !in slots && it in addedNames }.maxByOrNull { byName.getValue(it).size }
    if (newKey != null) slots[newKey] = SECOND
    val newRows = newKey?.let { byName.getValue(it) }
    val newName = newRows?.first()?.person

    val add = added.map { it to if (it.person.isEmpty()) null else slots[key(it.person)] }
    val counts = listOf(OWNER to owner.name, SECOND to (second?.name ?: newName), null to null)
        .mapNotNull { (slot, name) -> add.count { it.second == slot }.takeIf { it > 0 }?.let { name to it } }
    return Plan(add, RestoreSummary(added.size, rows.size - added.size, counts, newName), owner.id, second?.id,
        newRows?.minByOrNull { it.takenAt }?.centi ?: 0)
}

/** What [restore] would do now, writing nothing. */
fun Db.previewRestore(rows: List<CsvRow>): RestoreSummary = plan(rows).summary

/** Adds the new weigh-ins (and the second person, if needed), all or nothing. Never touches what's here. */
fun Db.restore(rows: List<CsvRow>): RestoreSummary = synchronized(this) { // as saveIfNew: a capture can't slip in between
    val db = writableDatabase
    db.beginTransaction()
    try {
        val plan = plan(rows)
        val secondId = plan.summary.newPerson?.let { addPerson(it, plan.newStartCenti, isMe = false) } ?: plan.secondId
        for ((row, slot) in plan.add) db.insertOrThrow("reading", null, ContentValues().apply {
            put("note", row.note)
            put("taken_at", row.takenAt)
            put("weight_centi", row.centi)
            put("scale_id", row.scaleId)
            put("raw_hex", row.rawHex)
            put("person_id", when (slot) { OWNER -> plan.ownerId; SECOND -> secondId; else -> null })
            // Sent, but the file has no ID: blank, and never sent again. With an ID, sending it again replaces the record.
            val unknown = row.hcId == null && row.sent
            put("hc_written", if (unknown) 1 else 0)
            put("hc_id", row.hcId ?: if (unknown) "" else "reading-${UUID.randomUUID()}")
        }).let { id -> for (name in row.tags) setTag(id, tagId(name), true) } // tagId: a removed tag stays removed
        db.setTransactionSuccessful()
        plan.summary
    } finally {
        db.endTransaction()
    }
}

internal fun restoreTitle(s: RestoreSummary) = "Restore ${s.added} weigh-in${if (s.added == 1) "" else "s"}?"

internal fun restoreBody(s: RestoreSummary) = listOfNotNull(
    s.counts.joinToString(" · ") { (name, n) -> "${name ?: "no name"} $n" }.ifEmpty { null },
    s.newPerson?.let { "$it will be added as the second person." },
    when (s.skipped) { 0 -> null; 1 -> "1 more is already here and will be skipped."; else -> "${s.skipped} more are already here and will be skipped." },
).joinToString("\n")
