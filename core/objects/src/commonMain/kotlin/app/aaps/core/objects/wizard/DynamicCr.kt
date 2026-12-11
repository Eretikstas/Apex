package app.aaps.core.objects.wizard

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.interfaces.Preferences

/**
 * Our addition (docs/OUR_CHANGES.md): dynamic CR from the autosens ratio, the way Trio does it. One place for the rule,
 * used by AutoISF (the loop) and by the bolus wizard.
 *
 * The strength f: CR in use = profile CR / f, so f above 1 means more insulin for the same carbs.
 * - autosens ratio above 1 (resistant): f = 1 + (ratio - 1) / 2, half of the change, as in Trio;
 * - ratio below 1 (sensitive): f = ratio, the full change, so less insulin comes at once;
 * - always between [MIN] and [MAX].
 *
 * AutoISF writes f with its time on every loop run while the switch is on. The wizard and the overview read it and
 * use 1.0 when the switch is off or the value is older than [MAX_AGE_MS] (the loop did not run).
 */
object DynamicCr {

    const val MIN = 0.8
    const val MAX = 1.2
    const val MAX_AGE_MS = 15 * 60_000L

    fun factor(autosensRatio: Double): Double {
        if (!autosensRatio.isFinite() || autosensRatio <= 0.0) return 1.0
        val f = if (autosensRatio > 1.0) 1.0 + (autosensRatio - 1.0) / 2.0 else autosensRatio
        return f.coerceIn(MIN, MAX)
    }

    /** What AutoISF calls on each run while the switch is on. */
    fun store(preferences: Preferences, factor: Double, now: Long) {
        preferences.put(DoubleNonKey.DynamicCrFactor, factor)
        preferences.put(LongNonKey.DynamicCrAt, now)
    }

    /** The strength in use now: 1.0 when the switch is off or the last value is too old. */
    fun current(preferences: Preferences, now: Long): Double {
        if (!preferences.get(BooleanKey.ApsAutoIsfDynamicCr)) return 1.0
        val at = preferences.get(LongNonKey.DynamicCrAt)
        if (now - at > MAX_AGE_MS || at > now + MAX_AGE_MS) return 1.0
        return preferences.get(DoubleNonKey.DynamicCrFactor).let { if (it.isFinite()) it.coerceIn(MIN, MAX) else 1.0 }
    }
}
