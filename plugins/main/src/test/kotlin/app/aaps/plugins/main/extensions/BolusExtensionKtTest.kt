package app.aaps.plugins.main.extensions

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.insulin.Insulin
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.objects.extensions.REGULAR_INSULIN_MAX_DURATION_MS
import app.aaps.core.objects.extensions.bolusLookbackMs
import app.aaps.core.objects.extensions.iobCalc
import app.aaps.plugins.insulin.InsulinLyumjevPlugin
import app.aaps.shared.tests.TestBaseWithProfile
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.Mockito

class BolusExtensionKtTest : TestBaseWithProfile() {

    @Mock lateinit var profileFunctions: ProfileFunction
    @Mock lateinit var uiInteraction: UiInteraction

    private lateinit var insulin: Insulin

    private val dia = 7.0

    @BeforeEach fun setup() {
        insulin = InsulinLyumjevPlugin(rh, profileFunctions, rxBus, aapsLogger, config, hardLimits, uiInteraction)
        Mockito.`when`(activePlugin.activeInsulin).thenReturn(insulin)
    }

    @Test fun iobCalc() {
        val bolus = BS(timestamp = now - 1, amount = 1.0, type = BS.Type.NORMAL)
        // there should be almost full IOB after now
        assertThat(bolus.iobCalc(activePlugin, now, dia).iobContrib).isWithin(0.01).of(1.0)
        // there should be less than 5% after DIA -1
        assertThat(
            bolus.iobCalc(activePlugin, now + T.hours(dia.toLong() - 1).msecs(), dia).iobContrib
        ).isLessThan(0.05)
        // there should be zero after DIA
        assertThat(bolus.iobCalc(activePlugin, now + T.hours(dia.toLong() + 1).msecs(), dia).iobContrib).isEqualTo(0.0)
        // no IOB for invalid record
        bolus.isValid = false
        assertThat(bolus.iobCalc(activePlugin, now + T.hours(1).msecs(), dia).iobContrib).isEqualTo(0.0)
        bolus.isValid = true
        bolus.type = BS.Type.PRIMING
        assertThat(bolus.iobCalc(activePlugin, now + T.hours(1).msecs(), dia).iobContrib).isEqualTo(0.0)
    }

    @Test fun iobCalc_usesPerBolusCfgWhenPresent() {
        val bolus = BS(timestamp = now - T.mins(30).msecs(), amount = 2.0, type = BS.Type.NORMAL)
        // Set a short peak to concentrate activity earlier
        bolus.icfg = ICfg(insulinLabel = "Lyumjev", insulinEndTime = (4 * 3600000L), peak = (45L * 60000L))
        val withCfg = bolus.iobCalc(activePlugin, now, dia)

        // Compare to default plugin-based calc
        bolus.icfg = null
        val withoutCfg = bolus.iobCalc(activePlugin, now, dia)

        // Per-bolus cfg should differ from plugin default at 30min post-bolus for 2U
        assertThat(withCfg.iobContrib).isNotEqualTo(withoutCfg.iobContrib)
    }

    private fun regularBolus(diaHours: Double, peakMinutes: Long = 0L) =
        BS(timestamp = now, amount = 4.0, type = BS.Type.NORMAL).apply {
            icfg = ICfg(insulinLabel = "Regular Insulin", insulinEndTime = (diaHours * 3600000.0).toLong(), peak = peakMinutes * 60000L)
        }

    private fun BS.at(minutes: Double) = iobCalc(activePlugin, now + (minutes * 60000.0).toLong(), dia)

    @Test fun regularInsulin_hasOnsetLagAndEndsAtDuration() {
        val bolus = regularBolus(diaHours = 8.0)
        assertThat(bolus.at(-1.0).iobContrib).isEqualTo(0.0)
        assertThat(bolus.at(0.0).iobContrib).isEqualTo(4.0)
        assertThat(bolus.at(20.0).iobContrib).isEqualTo(4.0)
        assertThat(bolus.at(20.0).activityContrib).isEqualTo(0.0)
        assertThat(bolus.at(479.0).iobContrib).isLessThan(0.01)
        assertThat(bolus.at(480.0).iobContrib).isEqualTo(0.0)
    }

    @Test fun regularInsulin_peaksNearDefaultPeakAndIsConsistent() {
        val bolus = regularBolus(diaHours = 8.0)
        val peakMinute = (31..479).maxBy { bolus.at(it.toDouble()).activityContrib }
        assertThat(peakMinute.toDouble()).isWithin(2.0).of(180.0)

        var previousIob = 4.0
        var integratedActivity = 0.0
        for (minute in 31..479) {
            val current = bolus.at(minute.toDouble())
            assertThat(current.iobContrib).isAtMost(previousIob + 1e-9)
            assertThat(current.activityContrib).isAtLeast(0.0)
            val derivative = (bolus.at(minute - 0.5).iobContrib - bolus.at(minute + 0.5).iobContrib)
            assertThat(current.activityContrib).isWithin(1e-4).of(derivative)
            integratedActivity += current.activityContrib
            previousIob = current.iobContrib
        }
        assertThat(integratedActivity).isWithin(0.05).of(4.0)
    }

    @Test fun regularInsulin_handlesShortDurationsAndLegacyPeaks() {
        for (diaHours in listOf(4.0, 6.0, 16.0)) {
            for (peak in listOf(0L, 20L, 300L)) {
                val bolus = regularBolus(diaHours, peak)
                for (minute in 0..(diaHours * 60).toInt()) {
                    val result = bolus.at(minute.toDouble())
                    assertThat(result.iobContrib.isFinite()).isTrue()
                    assertThat(result.activityContrib.isFinite()).isTrue()
                    assertThat(result.iobContrib).isIn(com.google.common.collect.Range.closed(0.0, 4.0))
                }
            }
        }
    }

    @Test fun bolusLookback_coversLongestRegularDuration() {
        assertThat(bolusLookbackMs(5.0)).isEqualTo(REGULAR_INSULIN_MAX_DURATION_MS)
        assertThat(bolusLookbackMs(20.0)).isEqualTo(20L * 3600000L)
    }
}
