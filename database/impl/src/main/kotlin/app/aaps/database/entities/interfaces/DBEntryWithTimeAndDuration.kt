package app.aaps.database.entities.interfaces

interface DBEntryWithTimeAndDuration : DBEntryWithTime, DBEntryWithDuration

var DBEntryWithTimeAndDuration.end
    get() = timestamp + duration
    set(value) {
        duration = value - timestamp
        require(duration > 0)
    }