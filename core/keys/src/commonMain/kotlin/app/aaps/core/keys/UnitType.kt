package app.aaps.core.keys

/**
 * Enum defining unit types for preference values.
 * Used to format values with appropriate units in UI.
 *
 * The mapping from a unit to its text lives in `:core:ui` (`UnitTypeText.kt`), not here, so that
 * this file stays free of Android resources.
 */
enum class UnitType {

    NONE,
    GRAMS,
    MIN,
    SEC,
    HOURS,
    HOURS_DOUBLE,
    DAYS,
    PERCENT,
    INSULIN,
    INSULIN_INT,
    INSULIN_RATE,
    DOUBLE,
    DOUBLE_2,
    DOUBLE_3,
    MGDL,

    /**
     * A glucose range (a difference, not a glucose value), shown in the unit of the profile. The stored
     * number keeps its old form: below 10 is mmol/L, from 10 up is mg/dL (`GlucoseRange` in `:core:data`).
     * The key's `min` and `max` are in mg/dL.
     */
    GLUCOSE_RANGE,

    /**
     * A glucose value (or a glucose difference) stored in mg/dL and shown, and typed, in the unit of
     * the profile. Unlike [MGDL], which is always shown in mg/dL, a person on mmol/L sees mmol/L.
     * The key's `min`, `max` and default are in mg/dL. Used by the AIMI glucose settings.
     */
    GLUCOSE
}

/**
 * Returns the number of decimal places for this unit type.
 */
fun UnitType.decimalPlaces(): Int = when (this) {
    UnitType.DOUBLE_3                                                               -> 3
    UnitType.DOUBLE_2                                                               -> 2
    UnitType.INSULIN, UnitType.INSULIN_RATE, UnitType.DOUBLE, UnitType.HOURS_DOUBLE -> 1
    else                                                                            -> 0
}

/**
 * Returns the step size for slider/increment controls.
 */
fun UnitType.step(): Double = when (this) {
    UnitType.DOUBLE_3                                                               -> 0.001
    UnitType.DOUBLE_2                                                               -> 0.01
    UnitType.INSULIN, UnitType.INSULIN_RATE, UnitType.DOUBLE, UnitType.HOURS_DOUBLE -> 0.1
    else                                                                            -> 1.0
}
