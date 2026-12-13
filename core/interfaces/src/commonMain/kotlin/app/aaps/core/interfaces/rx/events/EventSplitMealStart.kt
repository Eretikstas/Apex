package app.aaps.core.interfaces.rx.events

/**
 * Our addition (docs/OUR_CHANGES.md, user 13.12): the bolus wizard gave the first part of a split meal bolus. The
 * learner (if it runs on this phone and its split bolus is on) takes the rest from here with all its own rules.
 *
 * @param madeAt when the first part was given
 * @param slow the meal is slow (first part 50 %), else normal (60 %)
 * @param totalU the whole meal bolus the wizard found
 * @param firstU what the wizard gave now
 * @param carbsG the carbs of the meal
 */
class EventSplitMealStart(val madeAt: Long, val slow: Boolean, val totalU: Double, val firstU: Double, val carbsG: Double) : Event()
