package app.aaps.wear.interaction.menus

import android.os.Bundle
import app.aaps.core.interfaces.rx.events.EventWearToMobile
import app.aaps.core.interfaces.rx.weardata.EventData
import app.aaps.core.interfaces.rx.weardata.EventData.LoopStatesList.AvailableLoopState.LoopState
import app.aaps.wear.R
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
                when (state.state) {
                    LoopState.LOOP_OPEN   -> add(MenuItem(R.drawable.ic_loop_open, getString(R.string.menu_open_loop)))
                    LoopState.LOOP_LGS    -> add(MenuItem(R.drawable.ic_loop_lgs, getString(R.string.menu_lgs)))
                    LoopState.LOOP_CLOSED -> add(MenuItem(R.drawable.ic_loop_closed_green, getString(R.string.menu_closed_loop)))
                    else                  -> {}
                }
            }
        }
    }

    override fun doAction(position: String) {
        val states = loopStatesList ?: return
        val targetState = when (position) {
            getString(R.string.menu_open_loop)   -> LoopState.LOOP_OPEN
            getString(R.string.menu_lgs)         -> LoopState.LOOP_LGS
            getString(R.string.menu_closed_loop) -> LoopState.LOOP_CLOSED
            else                                 -> return
        }
        val index = states.states.indexOfFirst { it.state == targetState }
        if (index >= 0) {
            rxBus.send(EventWearToMobile(EventData.LoopStateSelected(states.timeStamp, index)))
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
