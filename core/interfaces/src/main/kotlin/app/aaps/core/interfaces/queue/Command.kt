package app.aaps.core.interfaces.queue

interface Command {

    val commandType: CommandType
    val callback: Callback?

    enum class CommandType {
        BOLUS,
        SMB_BOLUS,
        CARBS_ONLY_TREATMENT,
        TEMPBASAL,
        EXTENDEDBOLUS,
        BASAL_PROFILE,
        READSTATUS,
        LOAD_TDD,
        CUSTOM_COMMAND
    }

    fun execute()
    fun status(): String
    fun log(): String
    fun cancel()
}