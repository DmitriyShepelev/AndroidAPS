package app.aaps.plugins.sync.samsunghealth.events

import app.aaps.core.interfaces.rx.events.Event

class EventSamsungHealthStatus(
    val status: String,
    val isConnected: Boolean = false,
    val lastSync: Long = 0L,
    val queueSize: Long = 0L
) : Event()
