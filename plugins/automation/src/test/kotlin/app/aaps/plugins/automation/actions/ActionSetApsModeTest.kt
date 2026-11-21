package app.aaps.plugins.automation.actions

import app.aaps.core.data.aps.ApsMode
import app.aaps.core.interfaces.queue.Callback
import app.aaps.core.keys.StringKey
import app.aaps.core.objects.constraints.ConstraintObject
import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`

class ActionSetApsModeTest : ActionsTestBase() {

    private var storedMode = ApsMode.OPEN.name
    private var closedLoopBlocked = false

    @BeforeEach
    fun stub() {
        `when`(rh.gs(anyInt())).thenReturn("text")
        `when`(rh.gs(anyInt(), anyString(), anyString())).thenReturn("text")
        `when`(preferences.get(StringKey.LoopApsMode)).thenAnswer { storedMode }
        for (mode in listOf(ApsMode.CLOSED, ApsMode.OPEN, ApsMode.LGS))
            doAnswer { storedMode = mode.name; null }.`when`(preferences).put(StringKey.LoopApsMode, mode.name)
        // Mirrors SafetyPlugin: closed loop is refused while the stored mode is OPEN
        `when`(constraintsChecker.isClosedLoopAllowed()).thenAnswer {
            ConstraintObject(storedMode != ApsMode.OPEN.name && !closedLoopBlocked, aapsLogger)
        }
    }

    private fun run(mode: ApsMode): Boolean {
        var success: Boolean? = null
        ActionSetApsMode(injector).apply { apsMode.value = mode }.doAction(object : Callback() {
            override fun run() {
                success = result.success
            }
        })
        return success!!
    }

    @Test
    fun alreadySetDoesNothing() {
        storedMode = ApsMode.CLOSED.name
        assertThat(run(ApsMode.CLOSED)).isTrue()
        verify(loopPlugin, never()).handleApsModeChange(anyString())
    }

    @Test
    fun switchesOpenToClosedAndBack() {
        assertThat(run(ApsMode.CLOSED)).isTrue()
        assertThat(storedMode).isEqualTo(ApsMode.CLOSED.name)
        verify(loopPlugin).handleApsModeChange("Automation:ApsModeChange:CLOSED")

        assertThat(run(ApsMode.OPEN)).isTrue()
        assertThat(storedMode).isEqualTo(ApsMode.OPEN.name)
        verify(loopPlugin).handleApsModeChange("Automation:ApsModeChange:OPEN")
    }

    @Test
    fun closedLoopRefusedAndReverted() {
        closedLoopBlocked = true
        assertThat(run(ApsMode.CLOSED)).isFalse()
        assertThat(storedMode).isEqualTo(ApsMode.OPEN.name)
        verify(loopPlugin, never()).handleApsModeChange(anyString())
    }

    @Test
    fun yieldsToManualChange() {
        `when`(apsModeChangeTracker.isManualChangePending(anyLong())).thenReturn(true)
        assertThat(run(ApsMode.CLOSED)).isFalse()

        `when`(apsModeChangeTracker.isManualChangePending(anyLong())).thenReturn(false)
        `when`(apsModeChangeTracker.lastManualChange(anyLong())).thenReturn(now - 10_000L)
        assertThat(run(ApsMode.CLOSED)).isFalse()
        assertThat(storedMode).isEqualTo(ApsMode.OPEN.name)
        verify(loopPlugin, never()).handleApsModeChange(anyString())
    }

    @Test
    fun jsonRoundTrip() {
        val json = ActionSetApsMode(injector).apply { apsMode.value = ApsMode.LGS }.toJSON()
        val restored = ActionDummy(injector).instantiate(JSONObject(json)) as ActionSetApsMode
        assertThat(restored.apsMode.value).isEqualTo(ApsMode.LGS)
    }
}
