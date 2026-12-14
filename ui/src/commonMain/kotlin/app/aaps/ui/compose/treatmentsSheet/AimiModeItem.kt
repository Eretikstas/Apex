package app.aaps.ui.compose.treatmentsSheet

import androidx.compose.runtime.Immutable
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.ui.UiStrings

/**
 * One AIMI mode button of the Treatments sheet. A mode starts when a note with [keyword] is written
 * (see `Therapy` in AIMI); it runs for [durationMin].
 *
 * @property prebolus1 the first prebolus AIMI gives at the start, U; `null` when the mode has none.
 * @property prebolus2 the second prebolus, U; `null` when the mode has none.
 * @property confirmText what the mode does, shown before it starts.
 */
@Immutable
data class AimiModeItem(
    val keyword: String,
    val label: TextRef,
    val durationMin: Int,
    val kind: Kind,
    val prebolus1: Double? = null,
    val prebolus2: Double? = null,
    val confirmText: String = "",
) {

    enum class Kind {

        /** A meal: AIMI acts stronger on a rise, maybe with a prebolus. */
        MEAL,

        /** Less insulin: sport, sleep, low carb. */
        LESS_INSULIN,

        /** Ends the running mode. */
        STOP
    }
}

/** The AIMI modes in the order of the AIMI remote control. The keywords are never translated. */
internal object AimiModes {

    /** A mode before its prebolus values are read from the settings. */
    class Def(
        val keyword: String,
        val label: TextRef,
        val durationMin: Int,
        val kind: AimiModeItem.Kind,
        val prebolus1Key: DoubleKey? = null,
        val prebolus2Key: DoubleKey? = null,
    )

    const val STOP = "stop"

    val ALL: List<Def> = listOf(
        Def("bfast", UiStrings.dashboard_mode_breakfast, 60, AimiModeItem.Kind.MEAL, DoubleKey.OApsAIMIBFPrebolus, DoubleKey.OApsAIMIBFPrebolus2),
        Def("lunch", UiStrings.dashboard_mode_lunch, 60, AimiModeItem.Kind.MEAL, DoubleKey.OApsAIMILunchPrebolus, DoubleKey.OApsAIMILunchPrebolus2),
        Def("dinner", UiStrings.dashboard_mode_dinner, 60, AimiModeItem.Kind.MEAL, DoubleKey.OApsAIMIDinnerPrebolus, DoubleKey.OApsAIMIDinnerPrebolus2),
        Def("snack", UiStrings.dashboard_mode_snack, 30, AimiModeItem.Kind.MEAL, DoubleKey.OApsAIMISnackPrebolus),
        Def("highcarb", UiStrings.dashboard_mode_highcarb, 90, AimiModeItem.Kind.MEAL, DoubleKey.OApsAIMIHighCarbPrebolus, DoubleKey.OApsAIMIHighCarbPrebolus2),
        Def("meal", UiStrings.dashboard_mode_meal, 60, AimiModeItem.Kind.MEAL, DoubleKey.OApsAIMIMealPrebolus),
        // A declared meal with no prebolus. The keyword must not contain "meal" (see `Therapy`).
        Def("anticip", UiStrings.aimi_mode_meal_no_prebolus, 60, AimiModeItem.Kind.MEAL),
        Def("sport", UiStrings.dashboard_mode_sport, 120, AimiModeItem.Kind.LESS_INSULIN),
        Def("sleep", UiStrings.dashboard_mode_sleep, 480, AimiModeItem.Kind.LESS_INSULIN),
        Def("lowcarb", UiStrings.dashboard_mode_lowcarb, 180, AimiModeItem.Kind.LESS_INSULIN),
        // A stop note works only while it runs. One loop tick (5 min) is enough, and a longer one
        // would also end a mode started right after it.
        Def(STOP, UiStrings.aimi_mode_stop, 5, AimiModeItem.Kind.STOP),
    )
}
