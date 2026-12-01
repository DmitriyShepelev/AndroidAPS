package app.aaps.plugins.main.general.persistentNotification

import app.aaps.core.data.iob.CobInfo
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class PersistentNotificationPluginTest {

    @Test
    fun pumpInsulinGetsEverythingNotAttributedToAnotherType() {
        // Total 1.95 = Regular 1.25 + pump (bolus, basal, extended) 0.7
        val result = PersistentNotificationPlugin.iobByInsulinType(
            linkedMapOf("Regular Insulin" to 1.25, "Lyumjev" to 1.0), "Lyumjev", 1.95
        )
        assertThat(result.map { it.first }).containsExactly("Lyumjev", "Regular Insulin").inOrder()
        assertThat(result[0].second).isWithin(1e-9).of(0.7)
    }

    @Test
    fun typesWithoutIobAreOmitted() {
        val result = PersistentNotificationPlugin.iobByInsulinType(
            mapOf("Lyumjev" to 0.0, "Regular Insulin" to 0.004), "Lyumjev", 0.004
        )
        assertThat(result).isEmpty()
    }

    @Test
    fun cobIsHiddenOnlyWhenItWouldReadZero() {
        assertThat(PersistentNotificationPlugin.showCob(CobInfo(0, 0.4, 0.0))).isFalse()
        assertThat(PersistentNotificationPlugin.showCob(CobInfo(0, 0.0, 15.0))).isTrue()
        assertThat(PersistentNotificationPlugin.showCob(CobInfo(0, 12.0, 0.0))).isTrue()
        assertThat(PersistentNotificationPlugin.showCob(CobInfo(0, null, 0.0))).isTrue()
    }
}
