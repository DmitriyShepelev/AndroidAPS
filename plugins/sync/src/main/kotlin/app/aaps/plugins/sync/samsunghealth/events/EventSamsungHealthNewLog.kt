package app.aaps.plugins.sync.samsunghealth.events

import app.aaps.core.interfaces.rx.events.Event

class EventSamsungHealthNewLog(
    val action: String,
    val log: String
) : Event()
