package app.aaps.plugins.sync.meallogger

import app.aaps.core.data.model.data.Block
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

class JournalExportSupportTest {

    private val zone = ZoneId.of("America/New_York")
    private val hour = 3_600_000L

    private fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    /** 0.5 U/h 00:00–02:00, 0.8 U/h 02:00–06:00, 0.6 U/h for the rest of the day. */
    private val blocks = listOf(Block(2 * hour, 0.5), Block(4 * hour, 0.8), Block(18 * hour, 0.6))

    private fun rateAt(segments: List<ScheduledBasal.Segment>, time: Long) =
        segments.single { time >= it.start && time < it.end }.unitsPerHour

    @Test
    fun ordinaryDaySplitsAtBlockBoundaries() {
        val segments = ScheduledBasal.segments(
            listOf(ScheduledBasal.EffectiveSchedule(at("2026-10-01T00:00"), blocks)),
            at("2026-10-10T00:00"), at("2026-10-11T00:00"), zone
        )

        assertEquals(listOf(0.5, 0.8, 0.6), segments.map { it.unitsPerHour })
        assertEquals(at("2026-10-10T02:00"), segments[1].start)
        assertEquals(at("2026-10-10T06:00"), segments[2].start)
    }

    @Test
    fun springForwardSkipsTheMissingHour() {
        val from = at("2026-03-08T00:00")
        val until = at("2026-03-09T00:00")
        val segments = ScheduledBasal.segments(listOf(ScheduledBasal.EffectiveSchedule(from - hour, blocks)), from, until, zone)

        assertEquals(23 * hour, until - from)
        // 02:00 does not exist; the 0.8 U/h block begins at the transition (03:00 EDT).
        assertEquals(at("2026-03-08T03:00"), segments.first { it.unitsPerHour == 0.8 }.start)
        assertEquals(0.5, rateAt(segments, at("2026-03-08T01:59")))
    }

    @Test
    fun fallBackRepeatsWallClockHour() {
        val schedule = listOf(Block(hour + 30 * 60_000L, 0.5), Block(22 * hour + 30 * 60_000L, 0.9))
        val from = at("2026-11-01T00:00")
        val segments = ScheduledBasal.segments(listOf(ScheduledBasal.EffectiveSchedule(from - hour, schedule)), from, from + 25 * hour, zone)

        val firstOneFortyFive = ZonedDateTime.of(LocalDateTime.parse("2026-11-01T01:45"), zone).withEarlierOffsetAtOverlap()
        val secondOneFifteen = ZonedDateTime.of(LocalDateTime.parse("2026-11-01T01:15"), zone).withLaterOffsetAtOverlap()
        assertEquals(0.9, rateAt(segments, firstOneFortyFive.toInstant().toEpochMilli()))
        // After clocks go back, 01:15 occurs again and the earlier 0.5 U/h block applies again.
        assertEquals(0.5, rateAt(segments, secondOneFifteen.toInstant().toEpochMilli()))
    }

    @Test
    fun profileChangeAndUnknownGap() {
        val first = ScheduledBasal.EffectiveSchedule(at("2026-10-10T12:00"), listOf(Block(24 * hour, 0.6)))
        val second = ScheduledBasal.EffectiveSchedule(at("2026-10-10T18:00"), listOf(Block(24 * hour, 0.7)))
        val segments = ScheduledBasal.segments(listOf(second, first), at("2026-10-10T00:00"), at("2026-10-11T00:00"), zone)

        assertEquals(3, segments.size)
        assertNull(segments[0].unitsPerHour)
        assertEquals(at("2026-10-10T12:00"), segments[0].end)
        assertEquals(0.6, segments[1].unitsPerHour)
        assertEquals(0.7, segments[2].unitsPerHour)
    }

    @Test
    fun midnightGapUsesFirstValidTimeAsDayStartLikeAaps() {
        val santiago = ZoneId.of("America/Santiago")
        // Clocks jump from 00:00 to 01:00 on 2026-09-06; AAPS counts seconds from 01:00 that day.
        val from = LocalDateTime.parse("2026-09-06T01:00").atZone(santiago).toInstant().toEpochMilli()
        val segments = ScheduledBasal.segments(listOf(ScheduledBasal.EffectiveSchedule(from - hour, blocks)), from, from + 6 * hour, santiago)
        val twoThirty = LocalDateTime.parse("2026-09-06T02:30").atZone(santiago).toInstant().toEpochMilli()

        assertEquals(0.5, rateAt(segments, twoThirty))
    }

    @Test
    fun checkinRequiresValidStructuredFields() {
        assertDoesNotThrow { JournalValidation.validateCheckin(JSONObject().put("hunger", 3)) }
        assertDoesNotThrow { JournalValidation.validateCheckin(JSONObject().put("note", "legacy note")) }
        assertDoesNotThrow { JournalValidation.validateCheckin(JSONObject().put("weightLb", 162.4).put("note", "")) }
        assertThrows<IllegalArgumentException> { JournalValidation.validateCheckin(JSONObject().put("note", " ")) }
        assertThrows<IllegalArgumentException> { JournalValidation.validateCheckin(JSONObject().put("energy", 6)) }
        assertThrows<IllegalArgumentException> { JournalValidation.validateCheckin(JSONObject().put("hunger", 2.5)) }
    }

    @Test
    fun lowTreatmentRequiresPositiveCarbsAndKnownReason() {
        val valid = JSONObject().put("carbsGrams", 16).put("product", "Glucose tablets").put("bgMgdl", 64).put("reason", "low")
        assertDoesNotThrow { JournalValidation.validateLowTreatment(valid) }
        assertThrows<IllegalArgumentException> { JournalValidation.validateLowTreatment(JSONObject(valid.toString()).put("carbsGrams", 0)) }
        assertThrows<IllegalArgumentException> { JournalValidation.validateLowTreatment(JSONObject(valid.toString()).put("reason", "dessert")) }
        assertThrows<IllegalArgumentException> { JournalValidation.validateLowTreatment(JSONObject(valid.toString()).put("bgMgdl", 900)) }
    }
}
