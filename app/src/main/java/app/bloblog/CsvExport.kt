package app.bloblog

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** "wt" empties an existing file first; plain "w" may leave the tail of a longer one behind. */
internal fun writeCsv(resolver: ContentResolver, uri: Uri, csv: String) =
    resolver.openOutputStream(uri, "wt")!!.use { it.write(csv.toByteArray(Charsets.UTF_8)) }

/** The saved file's name, or null if its provider can't say. */
internal fun displayName(resolver: ContentResolver, uri: Uri): String? = try {
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
} catch (e: Exception) {
    null
}

/** Every weigh-in, oldest first, as RFC 4180 CSV (hidden person and unassigned included). */
fun weighInsCsv(db: Db, zone: ZoneId): String {
    val names = db.people().associate { it.id to it.name }
    val date = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(zone)
    val time = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)
    fun q(s: String) = if (s.any { it in ",\"\r\n" }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    return "date,time,weight_kg,person,in_health_connect\n" + db.latest(Int.MAX_VALUE).reversed().joinToString("") {
        val at = Instant.ofEpochMilli(it.takenAt)
        listOf(date.format(at), time.format(at), "%.2f".format(Locale.ROOT, it.weightCentiKg / 100.0),
            q(names[it.personId].orEmpty()), if (it.written) "yes" else "no").joinToString(",") + "\n"
    }
}
