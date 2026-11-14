package app.aaps.plugins.sync.meallogger

import app.aaps.core.data.model.data.Block
import app.aaps.core.objects.extensions.blockValueBySeconds
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/** Validation for structured journal entries; shared by the UI and the save path. */
internal object JournalValidation {

    const val TYPE_CHECKIN = "checkin"
    const val TYPE_LOW_TREATMENT = "lowTreatment"
    val LOW_TREATMENT_REASONS = listOf("low", "preventive", "unknown")

    /** Check-ins need at least one of hunger, energy, weight, or note. Older note-only entries stay valid. */
    fun validateCheckin(data: JSONObject) {
        val hunger = optionalInt(data, "hunger")
        val energy = optionalInt(data, "energy")
        val weight = optionalDouble(data, "weightLb")
        val note = data.optString("note", "").trim()
        hunger?.let { require(it in 1..5) { "Hunger must be 1–5" } }
        energy?.let { require(it in 1..5) { "Energy must be 1–5" } }
        weight?.let { require(it.isFinite() && it in 50.0..1000.0) { "Weight must be between 50 and 1000 lb" } }
        require(hunger != null || energy != null || weight != null || note.isNotEmpty()) { "Enter hunger, energy, weight, or a note" }
    }

    fun validateLowTreatment(data: JSONObject) {
        val carbs = optionalDouble(data, "carbsGrams")
        require(carbs != null && carbs.isFinite() && carbs > 0 && carbs <= 200) { "Carbs must be between 0 and 200 g" }
        require(data.optString("product", "").isNotBlank()) { "Enter what was taken" }
        optionalDouble(data, "bgMgdl")?.let { require(it.isFinite() && it in 20.0..600.0) { "Glucose must be 20–600 mg/dL" } }
        if (data.has("reason")) require(data.getString("reason") in LOW_TREATMENT_REASONS) { "Unknown reason" }
    }

    private fun optionalInt(data: JSONObject, key: String): Int? =
        if (!data.has(key) || data.isNull(key)) null else data.get(key).let { value ->
            require(value is Number && value.toDouble() % 1.0 == 0.0) { "$key must be a whole number" }
            value.toInt()
        }

    private fun optionalDouble(data: JSONObject, key: String): Double? =
        if (!data.has(key) || data.isNull(key)) null else data.get(key).let { value ->
            require(value is Number) { "$key must be a number" }
            value.toDouble()
        }
}

/**
 * Reconstructs the AAPS effective scheduled basal from effective profile switches.
 *
 * EPS basal blocks already include the profile percentage and timeshift. AAPS looks them up by local
 * wall-clock time in the device time zone, so segments split at block boundaries, midnight, and
 * daylight-saving transitions. This is the schedule AAPS used, not verified pump delivery.
 */
internal object ScheduledBasal {

    data class EffectiveSchedule(val start: Long, val basalBlocks: List<Block>)
    data class Segment(val start: Long, val end: Long, val unitsPerHour: Double?)

    /** [from, until). Time before the first schedule is reported as unknown (null rate). */
    fun segments(schedules: List<EffectiveSchedule>, from: Long, until: Long, zone: ZoneId): List<Segment> {
        if (from >= until) return emptyList()
        val sorted = schedules.filter { it.basalBlocks.isNotEmpty() }.sortedBy { it.start }
        val result = mutableListOf<Segment>()
        val firstStart = sorted.firstOrNull()?.start ?: until
        if (from < firstStart) result += Segment(from, minOf(firstStart, until), null)
        sorted.forEachIndexed { i, schedule ->
            val start = maxOf(schedule.start, from)
            val end = minOf(sorted.getOrNull(i + 1)?.start ?: until, until)
            if (start < end) result += segmentsFor(schedule.basalBlocks, start, end, zone)
        }
        return merge(result)
    }

    private fun segmentsFor(blocks: List<Block>, start: Long, end: Long, zone: ZoneId): List<Segment> {
        val rules = zone.rules
        val boundaries = sortedSetOf(start, end)
        val blockStarts = blocks.runningFold(0L) { acc, block -> acc + block.duration }.dropLast(1)
        var date = Instant.ofEpochMilli(start).atZone(zone).toLocalDate().minusDays(1)
        val lastDate = Instant.ofEpochMilli(end).atZone(zone).toLocalDate().plusDays(1)
        while (!date.isAfter(lastDate)) {
            for (offsetMs in blockStarts) {
                val local: LocalDateTime = date.atStartOfDay(zone).toLocalDateTime().plusNanos(offsetMs * 1_000_000L)
                val offsets = rules.getValidOffsets(local)
                val instants = if (offsets.isEmpty()) listOfNotNull(rules.getTransition(local)?.instant)
                else offsets.map { local.toInstant(it) }
                instants.map { it.toEpochMilli() }.filter { it in (start + 1) until end }.forEach(boundaries::add)
            }
            date = date.plusDays(1)
        }
        var transition = rules.nextTransition(Instant.ofEpochMilli(start))
        while (transition != null && transition.instant.toEpochMilli() < end) {
            boundaries += transition.instant.toEpochMilli()
            transition = rules.nextTransition(transition.instant)
        }
        return boundaries.toList().zipWithNext { a, b ->
            Segment(a, b, blocks.blockValueBySeconds(secondsFromMidnight(a, zone), 1.0, 0))
        }
    }

    /** Same as MidnightUtils.secondsFromMidnight, but for an explicit zone (origin is the day's first valid time). */
    private fun secondsFromMidnight(timestamp: Long, zone: ZoneId): Int {
        val time = Instant.ofEpochMilli(timestamp).atZone(zone)
        val midnight = time.toLocalDate().atStartOfDay(zone).toLocalTime()
        return Duration.between(midnight, time.toLocalTime()).seconds.toInt()
    }

    private fun merge(segments: List<Segment>): List<Segment> {
        val merged = mutableListOf<Segment>()
        for (segment in segments) {
            val last = merged.lastOrNull()
            if (last != null && last.end == segment.start && last.unitsPerHour == segment.unitsPerHour) {
                merged[merged.lastIndex] = last.copy(end = segment.end)
            } else merged += segment
        }
        return merged
    }
}
