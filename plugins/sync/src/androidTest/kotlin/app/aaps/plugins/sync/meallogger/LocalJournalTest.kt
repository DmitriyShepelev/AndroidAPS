package app.aaps.plugins.sync.meallogger

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LocalJournalTest {

    @Test
    fun recordsSurviveReopenAndEditingDoesNotDuplicate() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val databaseName = File(context.noBackupFilesDir, "journal-test-${UUID.randomUUID()}.db").absolutePath
        try {
            LocalJournal(context, databaseName).use { journal ->
                journal.save(JournalEvent("meal-1", "meal", 100L, JSONObject().put("name", "Lunch")))
                journal.save(JournalEvent("insulin-1", "injection", 90L, JSONObject().put("units", 2.0)))
                journal.save(JournalEvent("meal-1", "meal", 105L, JSONObject().put("name", "Edited lunch")))
            }
            LocalJournal(context, databaseName).use { journal ->
                assertEquals(2, journal.list().size)
                assertEquals("Edited lunch", journal.find("meal-1")?.data?.getString("name"))
                assertEquals(105L, journal.find("meal-1")?.timestamp)
                assertEquals(listOf("insulin-1"), journal.list(90L, 100L).map { it.id })
                assertNull(journal.find("missing"))
            }
        } finally {
            context.deleteDatabase(databaseName)
        }

        @Test
        fun pendingInjectionSurvivesReopenForRetryWithSameId() {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val databaseName = File(context.noBackupFilesDir, "journal-test-${UUID.randomUUID()}.db").absolutePath
            try {
                val pending = JSONObject().put("insulinType", "Regular Insulin").put("units", 2.0)
                    .put("aapsLinkState", "pending").put("aapsOriginalTimestamp", 100L)
                LocalJournal(context, databaseName).use {
                    it.save(JournalEvent("injection-1", "injection", 100L, pending))
                }
                LocalJournal(context, databaseName).use {
                    val entry = it.find("injection-1")!!
                    assertEquals("pending", entry.data.getString("aapsLinkState"))
                    assertEquals(100L, entry.data.getLong("aapsOriginalTimestamp"))
                    it.save(entry.copy(timestamp = 110L, data = JSONObject(entry.data.toString()).put("aapsLinkState", "linked")))
                    assertEquals(1, it.list().size)
                    assertEquals(110L, it.find("injection-1")!!.timestamp)
                }
            } finally {
                context.deleteDatabase(databaseName)
            }
        }
    }
}
