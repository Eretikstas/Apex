private class Factors {
    var acceIsf=1.0
    var bgIsf=1.0
    var ppIsf=1.0
    var duraIsf=1.0
    var finalIsf=1.0
}
private class Reference(private val w: AisfWeights) {
    private val autoISF_min get() = w.min
    private val autoISF_max get() = w.max
    private val bgAccel_ISF_weight get() = w.acce
    private val bgBrake_ISF_weight get() = w.brake
    private val pp_ISF_weight get() = w.pp
    private val dura_ISF_weight get() = w.dura
    private val lower_ISFrange_weight get() = w.lower
    private val higher_ISFrange_weight get() = w.higher
    private val consoleError = mutableListOf<String>()
    private val autoIsfFactors = Factors()
    private fun convert_bg(v: Double) = v.toString()
    private fun parabolaSourceLine(): String? = null
