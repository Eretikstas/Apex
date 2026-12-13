package app.aaps.core.objects.wizard

import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleNonKey
import app.aaps.core.keys.LongNonKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Our addition (docs/OUR_CHANGES.md): dynamic CR from the learner, by part of the day (user 12.12). One place for the
 * rule, used by AutoISF (the loop), the bolus wizard and the overview.
 *
 * The learner finds the real CR of each part of the day from clean meals and writes a CR multiplier for each hour:
 * CR in use = profile CR x multiplier. Above 1 = weaker CR (less insulin), below 1 = stronger CR (more insulin).
 *
 * Not glucose based like iAPS "Dynamic CR": there is no proof the CR follows glucose (Trio removed it), and AutoISF
 * already makes the ISF stronger at high glucose and after meals.
 *
 * Safety:
 * - always between [MIN] and [MAX];
 * - a stronger CR (multiplier below 1) only with its own switch, and never in the [RECENT_LOW_MIN] min after a low;
 * - 1.0 when the learned values are older than [LEARNED_MAX_AGE_MS] or the profile CR of that hour AT 100 % changed
 *   since the learner wrote them (a CR put into the profile): no double change. A profile switch with a percentage does
 *   NOT reset it (user 13.12): the learner measures each meal against the CR in effect then, percentage included, so
 *   the multiplier is a correction of whatever CR runs. Callers pass the CR at 100 %.
 */
object DynamicCr {

    const val MIN = 0.85
    const val MAX = 1.15
    /** The value the loop wrote is used by the wizard only this long (the loop did not run: profile CR). */
    const val MAX_AGE_MS = 15 * 60_000L
    const val LEARNED_MAX_AGE_MS = 14 * 24 * 3_600_000L
    const val BASE_TOLERANCE = 0.03
    const val RECENT_LOW_MIN = 45L

    /** What the learner wrote: a multiplier and the profile CR it was learned against, for each hour. */
    class Hourly(val multipliers: DoubleArray, val baseCr: DoubleArray) {

        init {
            require(multipliers.size == 24 && baseCr.size == 24)
        }
    }

    /** "m:base" for the 24 hours, comma separated. */
    fun encode(hourly: Hourly): String =
        (0 until 24).joinToString(",") { h -> "${round3(hourly.multipliers[h])}:${round3(hourly.baseCr[h])}" }

    fun decode(text: String): Hourly? {
        val parts = text.split(",")
        if (parts.size != 24) return null
        val m = DoubleArray(24)
        val b = DoubleArray(24)
        for (h in 0 until 24) {
            val p = parts[h].split(":")
            if (p.size != 2) return null
            m[h] = p[0].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            b[h] = p[1].toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        }
        return Hourly(m, b)
    }

    /**
     * The multiplier for the loop now and a short English reason for the log (empty when nothing to say). [learned] is
     * what the learner gives for this hour before the stronger switch and the after-low rule (1.0 when nothing is known):
     * the overview shows it as "not used" when it differs from [multiplier].
     */
    data class Result(val multiplier: Double, val reason: String, val learned: Double = multiplier)

    /** [profileCr100] is the profile CR of this hour at 100 % (the CR in use x percentage / 100). */
    @Suppress("LongParameterList")
    fun forHour(
        hourly: Hourly?,
        hour: Int,
        profileCr100: Double,
        learnedAt: Long,
        now: Long,
        allowStronger: Boolean,
        minutesSinceLow: Long?
    ): Result {
        if (hourly == null || hour !in 0..23) return Result(1.0, "")
        if (now - learnedAt > LEARNED_MAX_AGE_MS || learnedAt > now + MAX_AGE_MS) return Result(1.0, "learned values too old")
        val base = hourly.baseCr[hour]
        if (!profileCr100.isFinite() || profileCr100 <= 0.0 || abs(profileCr100 / base - 1.0) > BASE_TOLERANCE) return Result(1.0, "profile CR changed since learned")
        val m = hourly.multipliers[hour].coerceIn(MIN, MAX)
        if (m < 1.0 && !allowStronger) return Result(1.0, "stronger CR not allowed", m)
        if (m < 1.0 && minutesSinceLow != null && minutesSinceLow in 0..RECENT_LOW_MIN) return Result(1.0, "low in the last 45 min", m)
        return Result(m, "")
    }

    /**
     * What AutoISF calls on each run: the multiplier in use (1.0 when the switch is off) and the learned one before the
     * stronger switch and the after-low rule ([Result.learned]), for the overview.
     */
    fun store(preferences: Preferences, used: Double, learned: Double, now: Long) {
        preferences.put(DoubleNonKey.DynamicCrMultiplier, used)
        preferences.put(DoubleNonKey.DynamicCrPreview, learned)
        preferences.put(LongNonKey.DynamicCrAt, now)
    }

    /** The multiplier in use now (wizard): 1.0 when the switch is off or the last value is too old. */
    fun current(preferences: Preferences, now: Long): Double {
        if (!preferences.get(BooleanKey.ApsAutoIsfDynamicCr)) return 1.0
        if (!fresh(preferences, now)) return 1.0
        return preferences.get(DoubleNonKey.DynamicCrMultiplier).let { if (it.isFinite()) it.coerceIn(MIN, MAX) else 1.0 }
    }

    /** The learned multiplier of the last loop run (also with the switch off), null when old. For the overview. */
    fun preview(preferences: Preferences, now: Long): Double? {
        if (!fresh(preferences, now)) return null
        return preferences.get(DoubleNonKey.DynamicCrPreview).takeIf { it.isFinite() && it > 0.0 }?.coerceIn(MIN, MAX)
    }

    /** The hourly values the learner wrote, null when none or not readable (then the profile CR is used). */
    fun learned(preferences: Preferences): Hourly? = runCatching { decode(preferences.get(StringNonKey.LearnerCrLive)) }.getOrNull()

    private fun fresh(preferences: Preferences, now: Long): Boolean {
        val at = preferences.get(LongNonKey.DynamicCrAt)
        return at > 0L && now - at <= MAX_AGE_MS && at <= now + MAX_AGE_MS
    }

    private fun round3(v: Double): Double = (v * 1000.0).roundToInt() / 1000.0
}
