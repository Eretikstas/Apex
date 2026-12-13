package app.aaps.core.interfaces.aps

import kotlin.test.Test
import kotlinx.serialization.json.Json
import kotlin.concurrent.atomics.AtomicLong

class AutoIsfCycleTest {
    private val p = OapsProfileAutoIsf(
        dia = 1.0,
        min_5m_carbimpact = 1.0,
        max_iob = 1.0,
        max_daily_basal = 1.0,
        max_basal = 1.0,
        min_bg = 1.0,
        max_bg = 1.0,
        target_bg = 1.0,
        carb_ratio = 1.0,
        sens = 1.0,
        autosens_adjust_targets = true,
        max_daily_safety_multiplier = 1.0,
        current_basal_safety_multiplier = 1.0,
        high_temptarget_raises_sensitivity = true,
        low_temptarget_lowers_sensitivity = true,
        sensitivity_raises_target = true,
        resistance_lowers_target = true,
        adv_target_adjustments = true,
        exercise_mode = true,
        half_basal_exercise_target = 1,
        maxCOB = 1,
        skip_neutral_temps = true,
        remainingCarbsCap = 1,
        enableUAM = true,
        A52_risk_enable = true,
        SMBInterval = 1,
        enableSMB_with_COB = true,
        enableSMB_with_temptarget = true,
        allowSMB_with_high_temptarget = true,
        enableSMB_always = true,
        enableSMB_after_carbs = true,
        maxSMBBasalMinutes = 1,
        maxUAMSMBBasalMinutes = 1,
        bolus_increment = 1.0,
        carbsReqThreshold = 1,
        current_basal = 1.0,
        temptargetSet = true,
        autosens_max = 1.0,
        out_units = "fixture",
        lgsThreshold = null,
        variable_sens = 1.0,
        autoISF_version = "fixture",
        enable_autoISF = true,
        autoISF_max = 1.0,
        autoISF_min = 1.0,
        bgAccel_ISF_weight = 1.0,
        bgBrake_ISF_weight = 1.0,
        pp_ISF_weight = 1.0,
        lower_ISFrange_weight = 1.0,
        higher_ISFrange_weight = 1.0,
        dura_ISF_weight = 1.0,
        smb_delivery_ratio = 1.0,
        smb_delivery_ratio_min = 1.0,
        smb_delivery_ratio_max = 1.0,
        smb_delivery_ratio_bg_range = 1.0,
        smb_max_range_extension = 1.0,
        enableSMB_EvenOn_OddOff_always = true,
        iob_threshold_percent = 1,
        profile_percentage = 1
    )

    @OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
    @Test
    fun cycleEvidence() {
        val sequence = AtomicLong(0L)
        check(sequence.addAndFetch(1L) == 1L)
        val profile = p.copy(pp_ISF_weight = 1.1)
        fun row(i: Long, time: Long, input: OapsProfileAutoIsf = profile,
                stored: OapsProfileAutoIsf = input, change: Boolean = false): OapsProfileAutoIsf {
            val a = AutoIsfReadAudit()
            a.begin { it.value(input) }
            for (f in AutoIsfField.entries) check(a.read(f, f.value(input)) == f.value(input))
            if (change) a.read(AutoIsfField.LOWER, 2.0)
            val out = stored.copy(cycleEvidence = a.finish(stored, 7L, i, time, false))
            return Json.decodeFromString(OapsProfileAutoIsf.serializer(), Json.encodeToString(OapsProfileAutoIsf.serializer(), out))
        }
        check(Json.decodeFromString(OapsProfileAutoIsf.serializer(),Json.encodeToString(OapsProfileAutoIsf.serializer(),p)).cycleEvidence == null)
        for (m in 1..5) {
            val times = List(12) { 1_000_000L + it*m*60000L }
            val clean = times.mapIndexed { i,t -> row(i+1L,t) }
            fun ok(x: List<OapsProfileAutoIsf>) = compatibleAutoIsfChange(p,x,times,AutoIsfField.PP,true)
            check(ok(clean))
            check(!compatibleAutoIsfChange(p,clean,times,AutoIsfField.PP,false))
            check(!compatibleAutoIsfChange(p,clean,times,AutoIsfField.LOWER,true))
            check(!ok(clean.drop(1)) && !ok(clean.reversed()))
            val mixed = profile.copy(lower_ISFrange_weight = 1.2)
            for (i in times.indices) {
                val seq = i+1L
                val t = times[i]
                val e = clean[i].cycleEvidence!!
                for (bad in listOf(row(seq,t,mixed),row(seq,t,mixed,profile),row(seq,t,profile,mixed),
                    row(seq,t,change=true), row(seq+1,t), row(seq,t+1), profile,
                    profile.copy(cycleEvidence=e.copy(session=8)), profile.copy(cycleEvidence=e.copy(sequence=seq-1)), profile.copy(cycleEvidence=e.copy(version=2)),
                    profile.copy(cycleEvidence=e.copy(noLift=true)),profile.copy(cycleEvidence=e.copy(readMask=0)),
                    profile.copy(cycleEvidence=e.copy(weights=emptyList())),mixed.copy(cycleEvidence=e))) {
                    check(!ok(clean.toMutableList().apply { set(i,bad) }))
                }
            }
            check(!ok(times.mapIndexed { i,t -> row(i+1L,t,mixed) }))
        }
        for (field in AutoIsfField.entries) for (up in listOf(false, true)) {
            val x = if (up) 1.1 else 0.9
            val w = when (field) {
                AutoIsfField.ACCE -> p.copy(bgAccel_ISF_weight=x)
                AutoIsfField.BRAKE -> p.copy(bgBrake_ISF_weight=x)
                AutoIsfField.PP -> p.copy(pp_ISF_weight=x)
                AutoIsfField.DURA -> p.copy(dura_ISF_weight=x)
                AutoIsfField.LOWER -> p.copy(lower_ISFrange_weight=x)
                AutoIsfField.HIGHER -> p.copy(higher_ISFrange_weight=x)
                AutoIsfField.MIN -> p.copy(autoISF_min=x)
                AutoIsfField.MAX -> p.copy(autoISF_max=x)
            }
            val rows = listOf(row(1,1,w),row(2,180001,w))
            check(compatibleAutoIsfChange(p,rows,listOf(1L,180001L),field,up))
            check(!compatibleAutoIsfChange(p,rows,listOf(1L,180001L),field,!up))
        }
    }
}
