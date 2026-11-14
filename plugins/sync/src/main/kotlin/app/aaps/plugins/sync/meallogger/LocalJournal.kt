package app.aaps.plugins.sync.meallogger

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class JournalEvent(
    val id: String,
    val type: String,
    val timestamp: Long,
    val data: JSONObject
)

@Singleton
class LocalJournal internal constructor(context: Context, databaseName: String) :
    SQLiteOpenHelper(context, databaseName, null, 1) {

    @Inject constructor(context: Context) : this(context, File(context.noBackupFilesDir, "meal_logger_journal.db").absolutePath)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE events (id TEXT PRIMARY KEY NOT NULL, type TEXT NOT NULL, timestamp INTEGER NOT NULL, data TEXT NOT NULL)")
        db.execSQL("CREATE INDEX events_by_time ON events(timestamp DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw IllegalStateException("No journal migration from $oldVersion to $newVersion")
    }

    fun save(event: JournalEvent) {
        require(event.id.isNotBlank() && event.type.isNotBlank() && event.timestamp > 0)
        val values = ContentValues().apply {
            put("id", event.id)
            put("type", event.type)
            put("timestamp", event.timestamp)
            put("data", event.data.toString())
        }
        writableDatabase.insertWithOnConflict("events", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            .also { check(it != -1L) { "Could not save journal event" } }
    }

    /** Returns true if a row was removed. */
    fun delete(id: String): Boolean = writableDatabase.delete("events", "id = ?", arrayOf(id)) > 0

    fun find(id: String): JournalEvent? =
        readableDatabase.query("events", COLUMNS, "id = ?", arrayOf(id), null, null, null).use { cursor ->
            if (cursor.moveToFirst()) read(cursor) else null
        }

    fun list(from: Long = 0L, until: Long = Long.MAX_VALUE, limit: Int? = null): List<JournalEvent> {
        require(from <= until)
        return readableDatabase.query(
            "events", COLUMNS, "timestamp >= ? AND timestamp < ?",
            arrayOf(from.toString(), until.toString()), null, null, "timestamp DESC",
            limit?.toString()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(read(cursor))
            }
        }
    }

    private fun read(cursor: android.database.Cursor) = JournalEvent(
        id = cursor.getString(0),
        type = cursor.getString(1),
        timestamp = cursor.getLong(2),
        data = JSONObject(cursor.getString(3))
    )

    private companion object {
        val COLUMNS = arrayOf("id", "type", "timestamp", "data")
    }
}
