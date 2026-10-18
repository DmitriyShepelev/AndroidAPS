package app.aaps.core.objects.extensions

import app.aaps.core.data.iob.Iob
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.insulin.Insulin
import app.aaps.core.interfaces.plugin.ActivePlugin
import kotlin.math.exp
import kotlin.math.pow

/** Delay before injected Regular insulin starts acting. */
const val REGULAR_INSULIN_LAG_MINUTES = 30.0

/** Time from injection to peak Regular insulin activity when a bolus has no stored peak. */
const val REGULAR_INSULIN_DEFAULT_PEAK_MINUTES = 180.0

/** Longest Regular insulin duration accepted by the RegularInsulinDia preference. */
const val REGULAR_INSULIN_MAX_DURATION_MS = 16L * 60 * 60 * 1000

/** Bolus lookback covering both the profile DIA and the longest permitted Regular insulin duration. */
fun bolusLookbackMs(diaHours: Double): Long = maxOf((diaHours * 3600000.0).toLong(), REGULAR_INSULIN_MAX_DURATION_MS)

fun BS.iobCalc(activePlugin: ActivePlugin, time: Long, dia: Double): Iob {
    if (!isValid || type == BS.Type.PRIMING) return Iob()

    // For basal-insulin synthesized pulses and when no per-bolus configuration is provided,
    // fall back to the active insulin plugin behavior to ensure consistency with pump control.
    val cfg: ICfg? = icfg
    if (isBasalInsulin || cfg == null) {
        val insulinInterface: Insulin = activePlugin.activeInsulin
        return insulinInterface.iobCalcForTreatment(this, time, dia)
    }

    val label = cfg.insulinLabel
    if (label.equals("Regular Insulin", ignoreCase = true) || label.equals("Humulin R", ignoreCase = true)) {
        val diaHours = if (cfg.insulinEndTime > 0) cfg.insulinEndTime / 3600000.0 else dia
        return regularInsulinIobCalc(time, diaHours, cfg.peak / 60000.0)
    }

    // Compute using Oref curve with custom DIA and peak coming from the bolus-specific configuration.
    // cfg.insulinEndTime and cfg.peak are in milliseconds.
    val diaHours = if (cfg.insulinEndTime > 0) cfg.insulinEndTime / 3600000.0 else dia
    val peakMinutes = cfg.peak / 60000.0
    
    // Validate parameters before attempting Oref calculation
    // If invalid, fall back to default insulin plugin to ensure accurate IOB
    val td = diaHours * 60.0
    if (peakMinutes <= 0 || Math.abs(td - 2 * peakMinutes) < 0.001) {
        // Invalid configuration: peak time must be positive and not equal to half the duration
        // Fall back to the active insulin plugin to maintain accurate IOB tracking
        val insulinInterface: Insulin = activePlugin.activeInsulin
        return insulinInterface.iobCalcForTreatment(this, time, dia)
    }
    
    return orefIobCalcUsingParams(time, diaHours, peakMinutes)
}

private fun BS.orefIobCalcUsingParams(time: Long, diaHours: Double, peakMinutes: Double): Iob {
    val result = Iob()
    if (amount == 0.0) return result

    val bolusTime = timestamp
    val tMinutes = (time - bolusTime) / 1000.0 / 60.0
    val td = diaHours * 60.0
    val tp = peakMinutes

    // Calculate IOB only if time is within the duration of insulin action
    if (tMinutes < td) {
        val tau = tp * (1 - tp / td) / (1 - 2 * tp / td)
        val a = 2 * tau / td
        val s = 1 / (1 - a + (1 + a) * exp(-td / tau))
        result.activityContrib = amount * (s / tau.pow(2.0)) * tMinutes * (1 - tMinutes / td) * exp(-tMinutes / tau)
        result.iobContrib = amount * (1 - s * (1 - a) * ((tMinutes.pow(2.0) / (tau * td * (1 - a)) - tMinutes / tau - 1) * exp(-tMinutes / tau) + 1))
    }
    return result
}

/**
 * Regular insulin: full IOB during an onset lag, then the oref exponential curve over the
 * remaining duration. The IOB expression is rearranged to avoid dividing by (1 - a).
 */
private fun BS.regularInsulinIobCalc(time: Long, diaHours: Double, storedPeakMinutes: Double): Iob {
    val result = Iob()
    val totalMinutes = diaHours * 60.0
    if (amount == 0.0 || !totalMinutes.isFinite() || totalMinutes <= REGULAR_INSULIN_LAG_MINUTES) return result

    val tMinutes = (time - timestamp) / 60000.0
    if (tMinutes < 0.0 || tMinutes >= totalMinutes) return result
    if (tMinutes <= REGULAR_INSULIN_LAG_MINUTES) {
        result.iobContrib = amount
        return result
    }

    val td = totalMinutes - REGULAR_INSULIN_LAG_MINUTES
    val peakFromInjection = if (storedPeakMinutes > REGULAR_INSULIN_LAG_MINUTES) storedPeakMinutes else REGULAR_INSULIN_DEFAULT_PEAK_MINUTES
    // The oref curve requires 0 < tp < td/2; stay clear of the singular boundary.
    val tp = (peakFromInjection - REGULAR_INSULIN_LAG_MINUTES).coerceIn(0.1 * td, 0.45 * td)
    val t = tMinutes - REGULAR_INSULIN_LAG_MINUTES
    val tau = tp * (1 - tp / td) / (1 - 2 * tp / td)
    val a = 2 * tau / td
    val s = 1 / (1 - a + (1 + a) * exp(-td / tau))
    val expT = exp(-t / tau)

    // activityContrib is U/min like the oref curves; callers multiply by sensitivity and 5.
    result.activityContrib = amount * (s / (tau * tau)) * t * (1 - t / td) * expT
    result.iobContrib = (amount * (1 - s * ((t * t / (tau * td) - (1 - a) * (t / tau + 1)) * expT + (1 - a))))
        .coerceIn(0.0, amount)
    return result
}