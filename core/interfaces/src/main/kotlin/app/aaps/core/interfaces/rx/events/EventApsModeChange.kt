package app.aaps.core.interfaces.rx.events

/**
 * Sent synchronously by the loop while handling an APS mode change: [Status.REQUESTED] when handling starts,
 * then [Status.CONFIRMED] or [Status.FAILED] (rolled back). A change superseded by a newer one reports nothing;
 * the newer change reports instead.
 * [initiator] identifies the source, e.g. "ApsModeChange:CLOSED" (LoopDialog/Wear/SMS),
 * "EventPreferenceChange:LoopApsMode" (preferences) or "Automation:ApsModeChange:CLOSED".
 */
class EventApsModeChange(val mode: String?, val initiator: String, val status: Status) : Event() {

    enum class Status { REQUESTED, CONFIRMED, FAILED }

    override fun toString(): String = "EventApsModeChange($mode, $initiator, $status)"
}
