package app.aaps.plugins.aps.openAPSAIMI.context

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent
import app.aaps.plugins.aps.openAPSAIMI.context.ContextIntent.*
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Offline parser pour contexte utilisateur (fallback sans LLM).
 * 
 * **Design** :
 * - Regex-based pattern matching
 * - Presets UI support
 * - Toujours disponible (pas de réseau requis)
 * - Moins précis que LLM mais robuste
 * 
 * **Usage** :
 * ```kotlin
 * val intents = parser.parse("cardio 1h")
 * // Returns: [Activity(intensity=HIGH, duration=60min, type=CARDIO)]
 * ```
 */
@SingleIn(AppScope::class)
class ContextParser @Inject constructor(
    private val aapsLogger: AAPSLogger
) {
    
    companion object {
        // Activity patterns
        private val CARDIO_PATTERNS = listOf(
            Regex("\\b(cardio|running|run|jogging|cycling|bike|swimming|swim|rowing|elliptical)\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(course|vélo|natation|nage|footing|courir|rameur|elliptique|sport|training|séance|entrainement)\\b", RegexOption.IGNORE_CASE)
        )
        
        private val STRENGTH_PATTERNS = listOf(
            Regex("\\b(strength|weight|lifting|gym|musculation|muscu)\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(poids|haltères|force)\\b", RegexOption.IGNORE_CASE)
        )
        
        private val YOGA_PATTERNS = listOf(
            Regex("\\b(yoga|stretching|pilates)\\b", RegexOption.IGNORE_CASE)
        )
        
        private val SPORT_PATTERNS = listOf(
            Regex("\\b(football|soccer|tennis|basketball|sport)\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(foot|basket|match)\\b", RegexOption.IGNORE_CASE)
        )
        
        private val WALKING_PATTERNS = listOf(
            Regex("\\b(walking|walk|marche|marcher|marchais|balade|promenade)\\b", RegexOption.IGNORE_CASE)
        )
        
        // Illness patterns
        private val ILLNESS_PATTERNS = listOf(
            Regex("\\b(sick|ill|fever|flu|cold|infection|malade|fièvre|grippe|rhume|pain|virus|covid)\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(resistant|résistant|douleur|virus|covid)\\b", RegexOption.IGNORE_CASE)
        )
        
        private val GASTRO_PATTERNS = listOf(
            Regex("\\b(gastro|stomach|nausea|vomit|diarrhea|estomac|nausée|diarrhée)\\b", RegexOption.IGNORE_CASE)
        )
        
        // Stress patterns
        private val STRESS_PATTERNS = listOf(
            Regex("\\b(stress|anxious|anxiety|worried|nerveux|anxiété)\\b", RegexOption.IGNORE_CASE)
        )
        
        private val WORK_PATTERNS = listOf(
            Regex("\\b(work|deadline|meeting|travail|réunion|boulot)\\b", RegexOption.IGNORE_CASE)
        )
        
        private val EXAM_PATTERNS = listOf(
            Regex("\\b(exam|test|examen)\\b", RegexOption.IGNORE_CASE)
        )
        
        // Meal patterns
        private val MEAL_PATTERNS = listOf(
            Regex("\\b(eating|meal|dinner|lunch|restaurant|repas|manger|dîner|déjeuner)\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(unannounced|non annoncé|surprise)\\b", RegexOption.IGNORE_CASE)
        )
        
        // Alcohol patterns
        private val ALCOHOL_PATTERNS = listOf(
            Regex("\\b(alcohol|drink|beer|wine|alcool|bière|vin)\\b", RegexOption.IGNORE_CASE)
        )
        
        // Travel patterns
        private val TRAVEL_PATTERNS = listOf(
            Regex("\\b(travel|flight|trip|voyage|vol|avion)\\b", RegexOption.IGNORE_CASE)
        )

        // Slow-carb / fat-protein meal patterns
        private val SLOW_CARB_PATTERNS = listOf(
            Regex("\\b(pizza|frites|fries|chips|burger|fromage|cheese|gras|gateau|dessert)\\b", RegexOption.IGNORE_CASE),
            Regex("\\b(fatty|fat meal|slow carb|repas lent|vetrijk|friet|kaas)\\b", RegexOption.IGNORE_CASE)
        )

        // Hypo / recovery patterns
        private val HYPO_PATTERNS = listOf(
            Regex("\\b(hypo|hypoglyc|low\\s?bg|going low|treating low|en hypo|sucre bas|resucrage)\\b", RegexOption.IGNORE_CASE)
        )
        
        // Russian words for the child situations and the labels. The text is lowercased first, and a
        // word must start at a word start (no letter before it); any ending after the stem is fine.
        private fun ru(vararg stems: String) = Regex("(?<!\\p{L})(?:" + stems.joinToString("|") + ")")

        private val SITUATION_PATTERNS: List<Pair<SituationKind, Regex>> = listOf(
            SituationKind.NOT_EATING to ru("не ест", "не ела", "не ел", "не кушает", "рвот", "тошн", "стошнил", "вырвал"),
            SituationKind.SCOOTER to ru("самокат"),
            SituationKind.DANCE to ru("танц"),
            SituationKind.SKATING to ru("коньк", "каток", "катке", "катка"),
            SituationKind.PLAYGROUND to ru("площадк"),
            SituationKind.PE_CLASS to ru("физкульт", "физра", "физ-ра"),
            SituationKind.POOL to ru("бассейн", "плаван"),
            SituationKind.TRAMPOLINE to ru("батут"),
            SituationKind.BICYCLE to ru("велосипед", "велик(?:е|а|у|ом)?(?!\\p{L})"),
            SituationKind.HEAT to ru("жара", "жарко", "жаре", "жару", "зной"),
            SituationKind.HOT_BATH to ru("ванн"),
            SituationKind.WINTER_PLAY to ru("снег", "снежк", "санк(?!ц)", "лыж", "зимние игры"),
        )

        private val NOTE_PATTERNS: List<Pair<NoteKind, Regex>> = listOf(
            NoteKind.HYPO_TREATED to ru("лечение гипо", "лечили гипо", "купировал"),
            NoteKind.CARTOONS to ru("мульт"),
            NoteKind.SLEEP to ru("сон", "спит", "спать", "уснул", "заснул"),
            NoteKind.KINDERGARTEN to ru("садик", "детский сад", "в саду"),
            NoteKind.PARTY to ru("праздник", "день рождения", "днюх", "утренник"),
        )

        // Duration patterns
        private val DURATION_HOUR_PATTERN = Regex("(\\d+)\\s*(?:h|hour|hours|heure|heures|ч|час)", RegexOption.IGNORE_CASE)
        private val DURATION_MIN_PATTERN = Regex("(\\d+)\\s*(?:m|min|minute|minutes?|мин)", RegexOption.IGNORE_CASE)
        
        // Intensity patterns
        private val INTENSITY_HIGH_PATTERNS = listOf(
            Regex("\\b(heavy|intense|hard|high|forte?|intense)\\b", RegexOption.IGNORE_CASE)
        )
        
        private val INTENSITY_LOW_PATTERNS = listOf(
            Regex("\\b(light|easy|low|légère?|facile|doux)\\b", RegexOption.IGNORE_CASE)
        )
        
        // Alcohol units pattern
        private val ALCOHOL_UNITS_PATTERN = Regex("(\\d+)\\s*(?:beer|beers|glass|glasses|verre|verres|bière|bières)", RegexOption.IGNORE_CASE)
    }
    
    /**
     * Parse user text into ContextIntents (offline mode).
     * 
     * @param text User input text
     * @return List of parsed intents (may be empty if no match)
     */
    fun parse(text: String): List<ContextIntent> {
        if (text.isBlank()) return emptyList()
        
        aapsLogger.debug(LTag.AIMI, "[ContextParser] Parsing offline: '$text'")
        
        val intents = mutableListOf<ContextIntent>()
        val now = aimiWallClockMs()
        
        // Try to match each category
        intents += matchSituations(text, now)
        intents += matchNotes(text, now)
        matchActivity(text, now)?.let { intents.add(it) }
        matchIllness(text, now)?.let { intents.add(it) }
        matchStress(text, now)?.let { intents.add(it) }
        matchHypoRecovery(text, now)?.let { intents.add(it) }
        // Slow-carb takes precedence over generic meal-risk (avoids double intent on "repas gras").
        val slow = matchSlowCarbMeal(text, now)?.also { intents.add(it) }
        if (slow == null) matchMealRisk(text, now)?.let { intents.add(it) }
        matchAlcohol(text, now)?.let { intents.add(it) }
        matchTravel(text, now)?.let { intents.add(it) }
        
        if (intents.isEmpty()) {
            aapsLogger.warn(LTag.AIMI, "[ContextParser] No pattern matched: '$text'")
        } else {
            aapsLogger.info(LTag.AIMI, "[ContextParser] Parsed ${intents.size} intent(s) offline")
        }
        
        return intents
    }
    
    /**
     * Parse from preset (UI button).
     * 
     * @param preset Preset definition
     * @return Single intent
     */
    fun parsePreset(preset: ContextPreset): ContextIntent {
        val now = aimiWallClockMs()

        preset.type.situation?.let { kind ->
            return Situation(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = kind.intensity,
                confidence = 1.0f,
                kind = kind
            )
        }
        preset.type.note?.let { kind ->
            return Note(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                kind = kind
            )
        }

        return when (preset.type) {
            PresetType.CARDIO -> Activity(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                activityType = Activity.ActivityType.CARDIO
            )
            
            PresetType.STRENGTH -> Activity(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                activityType = Activity.ActivityType.STRENGTH
            )
            
            PresetType.YOGA -> Activity(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                activityType = Activity.ActivityType.YOGA
            )
            
            PresetType.SPORT -> Activity(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                activityType = Activity.ActivityType.SPORT_INTENSE
            )
            
            PresetType.WALKING -> Activity(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                activityType = Activity.ActivityType.WALKING
            )
            
            PresetType.SICK -> Illness(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                symptomType = Illness.SymptomType.GENERAL
            )
            
            PresetType.STRESS -> Stress(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                stressType = Stress.StressType.EMOTIONAL
            )
            
            PresetType.MEAL_RISK -> UnannouncedMealRisk(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f
            )
            
            PresetType.ALCOHOL -> Alcohol(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                units = 2f  // Default 2 units
            )
            
            PresetType.TRAVEL -> Travel(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f,
                timezoneShiftHours = 0
            )
            PresetType.SLOW_CARB -> SlowCarbMeal(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f
            )
            PresetType.HYPO_RECOVERY -> HypoRecovery(
                startTimeMs = now,
                durationMs = preset.defaultDuration.inWholeMilliseconds,
                intensity = preset.defaultIntensity,
                confidence = 1.0f
            )
            // Situations and labels are built above and return early.
            else -> error("Preset ${preset.type} has no builder")
        }
    }
    
    // Private matchers

    /** Child situations from Russian text. Duration from the text, else the default of the kind. */
    private fun matchSituations(text: String, baseTimeMs: Long): List<Situation> {
        val lower = text.lowercase()
        val duration = extractDuration(text)
        return SITUATION_PATTERNS
            .filter { (_, regex) -> regex.containsMatchIn(lower) }
            .map { (kind, _) ->
                Situation(
                    startTimeMs = baseTimeMs,
                    durationMs = (duration ?: kind.defaultDuration).inWholeMilliseconds,
                    intensity = kind.intensity,
                    confidence = 0.85f,  // Lower confidence for offline parsing
                    kind = kind
                )
            }
    }

    /** Labels from Russian text. They never change the dose. */
    private fun matchNotes(text: String, baseTimeMs: Long): List<Note> {
        val lower = text.lowercase()
        val duration = extractDuration(text)
        return NOTE_PATTERNS
            .filter { (_, regex) -> regex.containsMatchIn(lower) }
            .map { (kind, _) ->
                Note(
                    startTimeMs = baseTimeMs,
                    durationMs = (duration ?: kind.defaultDuration).inWholeMilliseconds,
                    confidence = 0.85f,
                    kind = kind
                )
            }
    }
    
    private fun matchActivity(text: String, baseTimeMs: Long): Activity? {
        val activityType = when {
            CARDIO_PATTERNS.any { it.containsMatchIn(text) } -> Activity.ActivityType.CARDIO
            STRENGTH_PATTERNS.any { it.containsMatchIn(text) } -> Activity.ActivityType.STRENGTH
            YOGA_PATTERNS.any { it.containsMatchIn(text) } -> Activity.ActivityType.YOGA
            SPORT_PATTERNS.any { it.containsMatchIn(text) } -> Activity.ActivityType.SPORT_INTENSE
            WALKING_PATTERNS.any { it.containsMatchIn(text) } -> Activity.ActivityType.WALKING
            else -> return null
        }
        
        val duration = extractDuration(text) ?: 60.minutes
        val intensity = extractIntensity(text) ?: when (activityType) {
            Activity.ActivityType.CARDIO, Activity.ActivityType.SPORT_INTENSE -> Intensity.HIGH
            Activity.ActivityType.STRENGTH -> Intensity.MEDIUM
            Activity.ActivityType.YOGA, Activity.ActivityType.WALKING -> Intensity.LOW
        }
        
        return Activity(
            startTimeMs = baseTimeMs,
            durationMs = duration.inWholeMilliseconds,
            intensity = intensity,
            confidence = 0.85f,  // Lower confidence for offline parsing
            activityType = activityType
        )
    }
    
    private fun matchIllness(text: String, baseTimeMs: Long): Illness? {
        val symptomType = when {
            GASTRO_PATTERNS.any { it.containsMatchIn(text) } -> Illness.SymptomType.GASTRO
            ILLNESS_PATTERNS.any { it.containsMatchIn(text) } -> Illness.SymptomType.GENERAL
            else -> return null
        }
        
        val duration = extractDuration(text) ?: 12.hours  // Default 12h for illness
        val intensity = extractIntensity(text) ?: Intensity.MEDIUM
        
        return Illness(
            startTimeMs = baseTimeMs,
            durationMs = duration.inWholeMilliseconds,
            intensity = intensity,
            confidence = 0.80f,
            symptomType = symptomType
        )
    }
    
    private fun matchStress(text: String, baseTimeMs: Long): Stress? {
        val stressType = when {
            EXAM_PATTERNS.any { it.containsMatchIn(text) } -> Stress.StressType.EXAM
            WORK_PATTERNS.any { it.containsMatchIn(text) } -> Stress.StressType.WORK
            STRESS_PATTERNS.any { it.containsMatchIn(text) } -> Stress.StressType.EMOTIONAL
            else -> return null
        }
        
        val duration = extractDuration(text) ?: 8.hours  // Default 8h for stress
        val intensity = extractIntensity(text) ?: Intensity.MEDIUM
        
        return Stress(
            startTimeMs = baseTimeMs,
            durationMs = duration.inWholeMilliseconds,
            intensity = intensity,
            confidence = 0.80f,
            stressType = stressType
        )
    }
    
    private fun matchMealRisk(text: String, baseTimeMs: Long): UnannouncedMealRisk? {
        if (!MEAL_PATTERNS.any { it.containsMatchIn(text) }) return null
        
        val duration = extractDuration(text) ?: 6.hours  // Default 6h window
        val intensity = extractIntensity(text) ?: Intensity.MEDIUM
        
        return UnannouncedMealRisk(
            startTimeMs = baseTimeMs,
            durationMs = duration.inWholeMilliseconds,
            intensity = intensity,
            confidence = 0.75f,
            riskWindow = duration
        )
    }

    private fun matchSlowCarbMeal(text: String, baseTimeMs: Long): SlowCarbMeal? {
        if (!SLOW_CARB_PATTERNS.any { it.containsMatchIn(text) }) return null
        val duration = extractDuration(text) ?: 5.hours
        val intensity = extractIntensity(text) ?: Intensity.MEDIUM
        return SlowCarbMeal(
            startTimeMs = baseTimeMs,
            durationMs = duration.inWholeMilliseconds,
            intensity = intensity,
            confidence = 1.0f
        )
    }

    private fun matchHypoRecovery(text: String, baseTimeMs: Long): HypoRecovery? {
        if (!HYPO_PATTERNS.any { it.containsMatchIn(text) }) return null
        val duration = extractDuration(text) ?: 60.minutes
        val intensity = extractIntensity(text) ?: Intensity.MEDIUM
        return HypoRecovery(
            startTimeMs = baseTimeMs,
            durationMs = duration.inWholeMilliseconds,
            intensity = intensity,
            confidence = 1.0f
        )
    }

    private fun matchAlcohol(text: String, baseTimeMs: Long): Alcohol? {
        if (!ALCOHOL_PATTERNS.any { it.containsMatchIn(text) }) return null
        
        val units = ALCOHOL_UNITS_PATTERN.find(text)?.groupValues?.get(1)?.toFloatOrNull() ?: 2f
        val intensity = when {
            units > 3f -> Intensity.HIGH
            units > 1.5f -> Intensity.MEDIUM
            else -> Intensity.LOW
        }
        
        return Alcohol(
            startTimeMs = baseTimeMs,
            durationMs = 12.hours.inWholeMilliseconds,  // Fixed 12h for alcohol
            intensity = intensity,
            confidence = 0.90f,
            units = units
        )
    }
    
    private fun matchTravel(text: String, baseTimeMs: Long): Travel? {
        if (!TRAVEL_PATTERNS.any { it.containsMatchIn(text) }) return null
        
        val duration = extractDuration(text) ?: 24.hours  // Default 1 day
        val intensity = extractIntensity(text) ?: Intensity.MEDIUM
        
        return Travel(
            startTimeMs = baseTimeMs,
            durationMs = duration.inWholeMilliseconds,
            intensity = intensity,
            confidence = 0.70f,
            timezoneShiftHours = 0  // Can't extract timezone from text easily
        )
    }
    
    // Helpers
    
    private fun extractDuration(text: String): Duration? {
        val hoursMatch = DURATION_HOUR_PATTERN.find(text)
        val minsMatch = DURATION_MIN_PATTERN.find(text)
        
        val hours = hoursMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val mins = minsMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        
        if (hours == 0 && mins == 0) return null
        
        return (hours.hours + mins.minutes)
    }
    
    private fun extractIntensity(text: String): Intensity? {
        return when {
            INTENSITY_HIGH_PATTERNS.any { it.containsMatchIn(text) } -> Intensity.HIGH
            INTENSITY_LOW_PATTERNS.any { it.containsMatchIn(text) } -> Intensity.LOW
            else -> null
        }
    }
}

/**
 * Enum for UI presets.
 */
enum class PresetType(
    /** Set for the everyday child situations: the levers come from this table. */
    val situation: SituationKind? = null,
    /** Set for the labels: journal and Nightscout only, no dose change. */
    val note: NoteKind? = null,
) {
    SCOOTER(situation = SituationKind.SCOOTER),
    DANCE(situation = SituationKind.DANCE),
    SKATING(situation = SituationKind.SKATING),
    PLAYGROUND(situation = SituationKind.PLAYGROUND),
    PE_CLASS(situation = SituationKind.PE_CLASS),
    POOL(situation = SituationKind.POOL),
    TRAMPOLINE(situation = SituationKind.TRAMPOLINE),
    BICYCLE(situation = SituationKind.BICYCLE),
    HEAT(situation = SituationKind.HEAT),
    HOT_BATH(situation = SituationKind.HOT_BATH),
    WINTER_PLAY(situation = SituationKind.WINTER_PLAY),
    NOT_EATING(situation = SituationKind.NOT_EATING),
    NOTE_CARTOONS(note = NoteKind.CARTOONS),
    NOTE_SLEEP(note = NoteKind.SLEEP),
    NOTE_KINDERGARTEN(note = NoteKind.KINDERGARTEN),
    NOTE_PARTY(note = NoteKind.PARTY),
    NOTE_HYPO_TREATED(note = NoteKind.HYPO_TREATED),
    CARDIO,
    STRENGTH,
    YOGA,
    SPORT,
    WALKING,
    SICK,
    STRESS,
    MEAL_RISK,
    ALCOHOL,
    TRAVEL,
    SLOW_CARB,
    HYPO_RECOVERY;

    val isNote: Boolean get() = note != null
}

/**
 * Preset definition for UI buttons.
 *
 * [displayName] is only used in logs. The screen shows a translated label per [type].
 */
data class ContextPreset(
    val type: PresetType,
    val displayName: String,
    val defaultDuration: Duration,
    val defaultIntensity: Intensity
) {
    companion object {
        /** The child situations first (used most), then the original presets, then the labels. */
        private val SITUATION_PRESETS = PresetType.entries.mapNotNull { type ->
            type.situation?.let { ContextPreset(type, it.name, it.defaultDuration, it.intensity) }
        }

        private val NOTE_PRESETS = PresetType.entries.mapNotNull { type ->
            type.note?.let { ContextPreset(type, "Note ${it.name}", it.defaultDuration, Intensity.LOW) }
        }

        val ALL_PRESETS = SITUATION_PRESETS + listOf(
            ContextPreset(PresetType.CARDIO, "Cardio", 60.minutes, Intensity.HIGH),
            ContextPreset(PresetType.STRENGTH, "Musculation", 60.minutes, Intensity.MEDIUM),
            ContextPreset(PresetType.YOGA, "Yoga", 45.minutes, Intensity.LOW),
            ContextPreset(PresetType.SPORT, "Sport", 90.minutes, Intensity.HIGH),
            ContextPreset(PresetType.WALKING, "Marche", 30.minutes, Intensity.LOW),
            ContextPreset(PresetType.SICK, "Malade", 12.hours, Intensity.MEDIUM),
            ContextPreset(PresetType.STRESS, "Stress", 8.hours, Intensity.MEDIUM),
            ContextPreset(PresetType.MEAL_RISK, "Repas non annoncé", 6.hours, Intensity.MEDIUM),
            ContextPreset(PresetType.ALCOHOL, "Alcool", 12.hours, Intensity.MEDIUM),
            ContextPreset(PresetType.TRAVEL, "Voyage", 24.hours, Intensity.MEDIUM),
            ContextPreset(PresetType.SLOW_CARB, "Repas lent (gras)", 5.hours, Intensity.MEDIUM),
            ContextPreset(PresetType.HYPO_RECOVERY, "Hypo / récup", 60.minutes, Intensity.MEDIUM)
        ) + NOTE_PRESETS
    }
}
