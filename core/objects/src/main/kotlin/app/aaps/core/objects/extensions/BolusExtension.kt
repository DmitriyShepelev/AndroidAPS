package app.aaps.core.objects.extensions

import app.aaps.core.data.iob.Iob
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.interfaces.insulin.Insulin
import app.aaps.core.interfaces.plugin.ActivePlugin
import kotlin.math.exp
import kotlin.math.pow

fun BS.iobCalc(activePlugin: ActivePlugin, time: Long, dia: Double): Iob {
    if (!isValid || type == BS.Type.PRIMING) return Iob()

    // For basal-insulin synthesized pulses and when no per-bolus configuration is provided,
    // fall back to the active insulin plugin behavior to ensure consistency with pump control.
    val cfg: ICfg? = icfg
    if (isBasalInsulin || cfg == null) {
        val insulinInterface: Insulin = activePlugin.activeInsulin
        return insulinInterface.iobCalcForTreatment(this, time, dia)
    }

    // If the bolus was recorded as Regular Insulin, use cubic decay B*(1 - 3(t/d)^2 + 2(t/d)^3)
    val label = cfg.insulinLabel
    if (label.equals("Regular Insulin", ignoreCase = true) || label.equals("Humulin R", ignoreCase = true)) {
        val diaHours = if (cfg.insulinEndTime > 0) cfg.insulinEndTime / 3600000.0 else dia
        return regularInsulinIobCalc(time, diaHours)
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

private fun BS.regularInsulinIobCalc(time: Long, diaHours: Double): Iob {
    val result = Iob()
    if (amount == 0.0) return result

    val bolusTime = timestamp
    val tMinutes = (time - bolusTime) / 1000.0 / 60.0
    val dMinutes = diaHours * 60.0
    if (tMinutes <= 0.0) return result
    if (tMinutes >= dMinutes) return result

    // x = t/d in [0,1]
    val x = tMinutes / dMinutes
    // IOB remaining fraction f(x) = 1 - 3x^2 + 2x^3
    val fractionRemaining = 1 - 3 * x.pow(2.0) + 2 * x.pow(3.0)
    result.iobContrib = amount * fractionRemaining

    // Activity is the time derivative of IOB (rate of insulin effect), positive magnitude as elsewhere
    // d/dt [B * (1 - 3x^2 + 2x^3)] where x=t/d -> B * ( -6x + 6x^2) * (1/d)
    val diob_dt = amount * (-6 * x + 6 * x * x) / dMinutes
    // Convert per-minute derivative to the activity scale used across the app (per 5 minutes)
    // Existing Oref activity is in U/min terms combined with sensitivity later using *5; keep units comparable
    result.activityContrib = -diob_dt // negative derivative means glucose-lowering effect; upstream multiplies by -sens*5
    return result
}