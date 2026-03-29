package app.aaps.core.nssdk.mapper

import app.aaps.core.nssdk.localmodel.entry.Direction
import app.aaps.core.nssdk.localmodel.entry.NSSgvV3
import app.aaps.core.nssdk.localmodel.entry.NsUnits
import app.aaps.core.nssdk.remotemodel.RemoteEntry
import com.google.gson.Gson
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

fun NSSgvV3.convertToRemoteAndBack(): NSSgvV3? =
    toRemoteEntry().toSgv()

fun String.toNSSgvV3(): NSSgvV3? =
    Gson().fromJson(this, RemoteEntry::class.java).toSgv()

internal fun RemoteEntry.toSgv(): NSSgvV3? {

    this.sgv ?: return null
    if (this.type != "sgv") return null

    return NSSgvV3(
        date = this.date ?: 0L,
        device = this.device,
        identifier = this.identifier,
        srvModified = this.srvModified,
        srvCreated = this.srvCreated,
        utcOffset = this.utcOffset,
        subject = this.subject,
        direction = Direction.INVALID,
        sgv = this.sgv,
        isReadOnly = this.isReadOnly == true,
        isValid = this.isValid != false,
        noise = null, // TODO: to Enum?
        filtered = null,
        unfiltered = null,
        units = NsUnits.fromString(this.units),
    )
}

private fun String?.toDirection(): Direction =
    Direction.entries.firstOrNull { it.nsName == this } ?: Direction.INVALID

private fun formatLocalTime(epochMs: Long?, utcOffsetMinutes: Long?): String? {
    if (epochMs == null) return null
    val offsetMs = (utcOffsetMinutes ?: 0L) * 60 * 1000
    val offsetSeconds = (offsetMs / 1000).toInt()
    val zoneOffset = ZoneOffset.ofTotalSeconds(offsetSeconds)
    val localTime = Instant.ofEpochMilli(epochMs).atOffset(zoneOffset)
    return localTime.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
}

internal fun NSSgvV3.toRemoteEntry(): RemoteEntry =
    RemoteEntry(
        type = "sgv",
        date = this.date,
        dateString = formatLocalTime(this.date, this.utcOffset),
        device = this.device,
        identifier = this.identifier,
        srvModified = this.srvModified,
        srvCreated = this.srvCreated,
        utcOffset = this.utcOffset,
        subject = this.subject,
        sgv = this.sgv,
        isReadOnly = this.isReadOnly,
        isValid = this.isValid,
        units = this.units.value
    )

