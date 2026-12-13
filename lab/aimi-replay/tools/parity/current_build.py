"""Generate offline replay for f47d58ba, synthetic default profile only."""
from pathlib import Path
import sys
import build
import cadence_build
from lower_build import once

DIR = "plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/"
PINS = {
    DIR+"OpenAPSAutoISFPlugin.kt": "002f967dbe430cad75794cd98cb906df98c233b1",
    DIR+"DetermineBasalAutoISF.kt": "992dcdfa7f36574997469ae662cee38876059a41",
    DIR+"guard/AimiGuards.kt": "170a5ef4cd2e997822e4d97139b8201d39221e86",
    DIR+"guard/BoostPolicy.kt": "ed94c4348404f7f6a4ba82c81ee30ebfaf1d01e6",
    DIR+"ngr/RiseCeilingGuard.kt": "124b1382e16f0fe12c3e93a50f7296533687a061",
    "core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/OapsProfileAutoIsf.kt":
        "09878e71f8e426d9acfe722c9d953b17dc8fac51",
}


def generate(root):
    extra = build.pinned(root, PINS)
    old = build.APP
    try:
        build.APP = {**old, **PINS}
        src = "\n".join(cadence_build.generate(root))
    finally:
        build.APP = old
    profile = extra["OapsProfileAutoIsf"]
    src = once(src, "    var profile_percentage: Int\n)", build.part(profile, "    var profile_percentage: Int"))
    src = once(src, "private class Reference(private val w: AisfWeights) {",
               "private class Reference(private val w: AisfWeights) {\n    private val noLift = false")
    for start, end in [("    private val nightGrowth =", "    private var riseCeilingRepeats"),
                       ("    private fun nightGrowthConfig(", "    private fun abortNonFinite(")]:
        src = once(src, build.part(src, start, end), "")
    src = once(src, build.part(src, "        val ngrConfig = nightGrowthConfig", "        if (ngrResult.reason"),
               """        check(!profile.night_growth)
        val ngrConfig = object { val extraIobPer30Min = 0.0; val headroomSlotCap = 0; val maxSMBClampU = 0.0 }
        val ngrResult = object { val reason = ""; val extraIOBHeadroomU = 0.0; val basalMultiplier = 1.0; val smbMultiplier = 1.0 }
""")
    for name in ("AimiGuards", "BoostPolicy", "RiseCeilingGuard"):
        src += "\n" + "\n".join(l for l in extra[name].splitlines() if not l.startswith(("import ", "package ")))
    # Report formatting only. RiseCeilingGuard never changes a command.
    src += "\nprivate fun ngrFmt1(x: Double) = x.toString()\n"
    src = once(src, "private val noLift = false", "private val noLift = clampLift")
    src += '\nprivate val clampLift = java.lang.Boolean.getBoolean("clampLift")\n'
    model = build.part(src, "    private fun windowSens(", "    private fun runTickAutoIsf(")
    src = once(src, model, once(model, "val l = lift.coerceIn(",
                               "val l = (if (clampLift) minOf(1.0, lift) else lift).coerceIn("))
    src = once(src, "            for ((name, obs) in cases) {", """
            for (p in listOf("PP+", "PP-")) for (l in listOf("LOWER+", "LOWER-")) {
                for (first in listOf(p,l)) {
                    val second = if (first == p) l else p
                    for (j in listOf(0, 7, 13, 23)) {
                        val change = stream == j && i in 180..209
                        cases["rare:$j:$first:$second"] = cases.getValue(if (change) "$p/$l" else first)
                    }
                }
            }
            for ((name, obs) in cases) {""")
    return src


if __name__ == "__main__":
    print(generate(Path(sys.argv[1])))
