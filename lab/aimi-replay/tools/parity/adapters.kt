@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)
import kotlin.math.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit
import kotlin.concurrent.atomics.AtomicBoolean
import java.time.Instant
import java.time.ZoneId

object Constants {
    const val NORMAL_TARGET_MGDL = 99
    fun isAboveNormalTarget(x: Double) = round(x) > NORMAL_TARGET_MGDL
    fun isBelowNormalTarget(x: Double) = round(x) < NORMAL_TARGET_MGDL
}
class T(private val m: Long) {
    companion object { fun mins(value: Long) = T(value) }
    fun msecs() = m * 60_000L
}
class Preferences
class ActivityState(val ratio: Double = 1.0, val activityDetected: Boolean = false, val inactivityDetected: Boolean = false)
fun activitySensitivityRatio(a: Double, b: Double, c: Boolean, d: Double): Double = error("Activity not supported")
object APSResult { enum class Algorithm { AUTO_ISF, UNKNOWN } }
class ProfileUtil { fun fromMgdlToStringInUnits(value: Double) = value.toString() }
object NumberFormat {
    val DECIMAL_2_UP_TO_3 = java.text.DecimalFormat("0.00#")
    val UP_TO_2_DECIMALS = java.text.DecimalFormat("0.##")
}
enum class TrendArrow { NONE, DOUBLE_UP, DOUBLE_DOWN, SINGLE_UP, SINGLE_DOWN, FORTY_FIVE_UP, FORTY_FIVE_DOWN, FLAT }
enum class SourceSensor { UNKNOWN }
data class GV(val timestamp: Long, val value: Double)
typealias GlucoseStatusAIMI = GlucoseStatusSMB
typealias AimiAdaptationStatus = Any
object LTag { const val GLUCOSE = 1 }
object AAPSLogger {
    fun info(vararg ignored: Any?) {}
    fun warn(vararg ignored: Any?) {}
    fun debug(vararg ignored: Any?) {}
}
val aapsLogger = AAPSLogger
class JSONObject {
    private val values = mutableMapOf<String, Any>()
    fun put(key: String, value: Any) = apply { values[key] = value }
    fun getJSONObject(key: String) = values[key] as JSONObject
    fun getDouble(key: String) = values[key] as Double
    fun optDouble(key: String, default: Double) = (values[key] as? Double) ?: default
    fun getInt(key: String) = values[key] as Int
    fun getLong(key: String) = values[key] as Long
    fun isNull(key: String) = values[key] == null
}
