package app.aaps.wear.interaction.menus

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import app.aaps.core.interfaces.rx.events.EventWearToMobile
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.rx.weardata.EventData.LoopStatesList.AvailableLoopState.LoopState
import app.aaps.wear.R
import app.aaps.wear.comm.DataLayerListenerServiceWear
import app.aaps.wear.interaction.actions.LoopStateTimedActivity
import app.aaps.wear.interaction.utils.MenuListActivity
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign

class LoopStatusMenuActivity : MenuListActivity() {

    private var loopStatesList: EventData.LoopStatesList? = null
    private val loopDisposable = CompositeDisposable()

    override fun onCreate(savedInstanceState: Bundle?) {
        setTitle(R.string.menu_loop_mode)
        super.onCreate(savedInstanceState)
        loopDisposable += rxBus
            .toObservable(EventData.LoopStatesList::class.java)
            .observeOn(aapsSchedulers.main)
            .subscribe { updateMenu() }
        rxBus.send(EventWearToMobile(EventData.LoopStatesRequest(System.currentTimeMillis())))
    }

    override fun onDestroy() {
        loopDisposable.clear()
        super.onDestroy()
    }

    override fun provideElements(): List<MenuItem> {
        loopStatesList = getLoopStates()
        val states = loopStatesList ?: return emptyList()
        return ArrayList<MenuItem>().apply {
            for (state in states.states) {
                val icon = when (state.state) {
                    LoopState.LOOP_OPEN       -> R.drawable.ic_loop_open
                    LoopState.LOOP_LGS        -> R.drawable.ic_loop_lgs
                    LoopState.LOOP_CLOSED     -> R.drawable.ic_loop_closed_green
                    LoopState.LOOP_DISABLE    -> R.drawable.ic_loop_disabled
                    LoopState.LOOP_ENABLE     -> R.drawable.ic_loop_closed_green
                    LoopState.LOOP_SUSPEND    -> R.drawable.ic_loop_paused
                    LoopState.LOOP_RESUME     -> R.drawable.ic_loop_resume
                    LoopState.PUMP_DISCONNECT -> R.drawable.ic_loop_disconnected
                    LoopState.PUMP_RECONNECT  -> R.drawable.ic_loop_reconnect
                    else                      -> continue
                }
                val label = when (state.state) {
                    LoopState.LOOP_OPEN       -> getString(R.string.menu_open_loop)
                    LoopState.LOOP_LGS        -> getString(R.string.menu_lgs)
                    LoopState.LOOP_CLOSED     -> getString(R.string.menu_closed_loop)
                    LoopState.LOOP_DISABLE    -> getString(R.string.menu_disable_loop)
                    LoopState.LOOP_ENABLE     -> getString(R.string.menu_enable_loop)
                    LoopState.LOOP_SUSPEND    -> getString(R.string.menu_suspend_loop)
                    LoopState.LOOP_RESUME     -> getString(R.string.menu_resume_loop)
                    LoopState.PUMP_DISCONNECT -> getString(R.string.menu_disconnect_pump)
                    LoopState.PUMP_RECONNECT  -> getString(R.string.menu_reconnect_pump)
                    else                      -> continue
                }
                add(MenuItem(icon, label))
            }
        }
    }

    override fun doAction(position: String) {
        val states = loopStatesList ?: return
        val targetState = when (position) {
            getString(R.string.menu_open_loop)       -> LoopState.LOOP_OPEN
            getString(R.string.menu_lgs)             -> LoopState.LOOP_LGS
            getString(R.string.menu_closed_loop)     -> LoopState.LOOP_CLOSED
            getString(R.string.menu_disable_loop)    -> LoopState.LOOP_DISABLE
            getString(R.string.menu_enable_loop)     -> LoopState.LOOP_ENABLE
            getString(R.string.menu_suspend_loop)    -> LoopState.LOOP_SUSPEND
            getString(R.string.menu_resume_loop)     -> LoopState.LOOP_RESUME
            getString(R.string.menu_disconnect_pump) -> LoopState.PUMP_DISCONNECT
            getString(R.string.menu_reconnect_pump)  -> LoopState.PUMP_RECONNECT
            else                                     -> return
        }
        val index = states.states.indexOfFirst { it.state == targetState }
        if (index < 0) return
        val state = states.states[index]

        when (targetState) {
            LoopState.LOOP_SUSPEND, LoopState.PUMP_DISCONNECT -> {
                // These need a duration picker
                startActivity(Intent(this, LoopStateTimedActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtras(Bundle().also { bundle ->
                        bundle.putString(
                            DataLayerListenerServiceWear.KEY_ACTION,
                            EventData.LoopStatePreSelect(
                                states.timeStamp, index, state.durations ?: listOf(), targetState
                            ).serialize()
                        )
                    })
                })
            }

            else -> {
                rxBus.send(EventWearToMobile(EventData.LoopStateSelected(states.timeStamp, index, loopState = targetState)))
                Toast.makeText(this, getString(R.string.action_loop_state_selected), Toast.LENGTH_LONG).show()
            }
        }
        finishAffinity()
    }

    private fun getLoopStates(): EventData.LoopStatesList =
        EventData.deserialize(
            sp.getString(
                R.string.key_loop_states_data,
                EventData.LoopStatesList(
                    0, arrayListOf(),
                    EventData.LoopStatesList.AvailableLoopState(LoopState.LOOP_UNKNOWN)
                ).serialize()
            )
        ) as EventData.LoopStatesList
}
