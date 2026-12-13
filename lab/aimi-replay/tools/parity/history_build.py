"""Compile the diagnostic learner method against in-memory APS result fixtures."""
from pathlib import Path
import sys
from build import part

root = Path(sys.argv[1])
method = (root / "plugins/learner/src/main/kotlin/app/aaps/plugins/learner/LearnerHistory.kt").read_text()
test = (root / "core/interfaces/src/commonTest/kotlin/app/aaps/core/interfaces/aps/AutoIsfCycleTest.kt").read_text()
print("""
import app.aaps.core.interfaces.aps.*
data class APSResult(
    val date: Long,
    val oapsProfileAutoIsf: OapsProfileAutoIsf?,
    val algorithm: Algorithm = Algorithm.AUTO_ISF,
    val stoppedEarly: Boolean = false
) {
    enum class Algorithm { AUTO_ISF, OTHER }
}
class FakeStore(var rows: List<APSResult>) {
    suspend fun getApsResults(start: Long, end: Long) = rows.filter { it.date in start..end }
}
class Reader(val persistenceLayer: FakeStore) {
""")
print(part(method, "    suspend fun matchesWeightHistory(", "    /** Special days"))
print("}")
print(part(test,"    private val p =", "    @OptIn"))
print("""
suspend fun main() {
    val store = FakeStore(emptyList())
    val reader = Reader(store)
    for (m in 1..5) {
        val times = List(12) { 1000L + it*m*60000L }
        val clean = times.mapIndexed { i,t ->
            val w = p.copy(pp_ISF_weight=1.1)
            val a = AutoIsfReadAudit()
            a.begin { it.value(w) }
            a.read(AutoIsfField.MAX,w.autoISF_max)
            a.read(AutoIsfField.PP,w.pp_ISF_weight)
            w.cycleEvidence = a.finish(w,3L,i+1L,t,false)
            APSResult(t,w)
        }
        suspend fun accepts(rows: List<APSResult>): Boolean {
            store.rows = rows
            return reader.matchesWeightHistory(p,times,AutoIsfField.PP,true)
        }
        check(accepts(clean.reversed()))
        check(!accepts(clean.drop(1)))
        check(!accepts(clean + clean.first()))
        for (i in clean.indices) {
            val r = clean[i]
            for (bad in listOf(r.copy(stoppedEarly=true),r.copy(algorithm=APSResult.Algorithm.OTHER),
                r.copy(date=r.date+1),r.copy(oapsProfileAutoIsf=null),
                r.copy(oapsProfileAutoIsf=r.oapsProfileAutoIsf!!.copy(cycleEvidence=null)))) {
                check(!accepts(clean.toMutableList().apply { set(i,bad) }))
            }
        }
    }
    println("OK: 5 complete histories and 310 negative controls (in-memory adapter)")
}
""")
