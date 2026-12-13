package app.aaps.core.interfaces.aps

import kotlinx.serialization.Serializable

/** Local evidence attached to an existing calculation profile. No recommendation or setting write. */
@Serializable
data class AutoIsfCycle(
    val version: Int,
    val session: Long,
    val sequence: Long,
    val timeMs: Long,
    val readMask: Int,
    val noLift: Boolean,
    val weights: List<Double>,
    val consistent: Boolean
)

enum class AutoIsfField {
    ACCE, BRAKE, PP, DURA, LOWER, HIGHER, MIN, MAX;

    fun value(p: OapsProfileAutoIsf): Double = when (this) {
        ACCE   -> p.bgAccel_ISF_weight
        BRAKE  -> p.bgBrake_ISF_weight
        PP     -> p.pp_ISF_weight
        DURA   -> p.dura_ISF_weight
        LOWER  -> p.lower_ISFrange_weight
        HIGHER -> p.higher_ISFrange_weight
        MIN    -> p.autoISF_min
        MAX    -> p.autoISF_max
    }
}

/** Per invocation. Read values pass through unchanged, even if a preference changes mid-run. */
class AutoIsfReadAudit {
    private var start: List<Double>? = null

    fun begin(value: (AutoIsfField) -> Double) {
        if (start != null || mask != 0) conflict = true
        start = AutoIsfField.entries.map(value)
    }

    private val seen = DoubleArray(AutoIsfField.entries.size)
    private var mask = 0
    private var conflict = false

    fun read(field: AutoIsfField, value: Double): Double {
        val bit = 1 shl field.ordinal
        if (!value.isFinite() || (mask and bit != 0 && value != seen[field.ordinal])) conflict = true
        seen[field.ordinal] = value
        mask = mask or bit
        return value
    }

    fun finish(profile: OapsProfileAutoIsf, session: Long, sequence: Long, timeMs: Long, noLift: Boolean): AutoIsfCycle {
        val before = start?.takeIf { w -> w.all { it.isFinite() } }.orEmpty()
        val matches = before.size == AutoIsfField.entries.size && profile.enable_autoISF && mask != 0 && !conflict && AutoIsfField.entries.all {
            val value = it.value(profile)
            value == before[it.ordinal] && (mask and (1 shl it.ordinal) == 0 || seen[it.ordinal] == value)
        }
        return AutoIsfCycle(1, session, sequence, timeMs, mask, noLift, before, matches)
    }
}

/** Strict interval check. Callers must also verify coverage of the requested start and end. */
fun stableAutoIsfWindow(profiles: List<OapsProfileAutoIsf>, expectedTimes: List<Long>): Boolean {
    if (expectedTimes.size < 2 || profiles.size != expectedTimes.size) return false
    val first = profiles.first()
    val start = first.cycleEvidence ?: return false
    if (start.sequence <= 0 || start.session <= 0 || first.autoISF_version.isBlank()) return false
    return profiles.withIndex().all { (i, p) ->
        val e = p.cycleEvidence ?: return false
        e.version == 1 && e.consistent && e.readMask in 128..255 && e.weights.size == AutoIsfField.entries.size && e.session == start.session &&
            e.sequence > 0 && e.sequence == start.sequence + i && e.timeMs == expectedTimes[i] &&
            e.timeMs > 0 && (i == 0 || e.timeMs > expectedTimes[i-1]) &&
            e.noLift == start.noLift && p.enable_autoISF && p.autoISF_version == first.autoISF_version &&
            AutoIsfField.entries.all { it.value(p).isFinite() && it.value(p) == it.value(first) && e.weights[it.ordinal] == it.value(p) }
    }
}

/** Veto only. A matching observed change is not evidence that it caused a glucose event. */
fun compatibleAutoIsfChange(
    reference: OapsProfileAutoIsf,
    profiles: List<OapsProfileAutoIsf>,
    expectedTimes: List<Long>,
    candidate: AutoIsfField,
    increased: Boolean
): Boolean {
    if (!stableAutoIsfWindow(profiles, expectedTimes)) return false
    val current = profiles.first()
    if (!reference.enable_autoISF || reference.autoISF_version != current.autoISF_version) return false
    if (AutoIsfField.entries.any { !it.value(reference).isFinite() }) return false
    if (AutoIsfField.entries.filter { it.value(reference) != it.value(current) } != listOf(candidate)) return false
    if ((candidate.value(current) > candidate.value(reference)) != increased) return false
    return profiles.any { p ->
        val evidence = p.cycleEvidence ?: return false
        !evidence.noLift && (evidence.readMask and (1 shl candidate.ordinal)) != 0
    }
}
