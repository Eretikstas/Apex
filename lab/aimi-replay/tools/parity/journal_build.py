"""Generate JVM test only, against the separate diagnostic branch and current.jar."""
import sys
from pathlib import Path
from build import part
from lower_build import once


def generate(src, root):
    d = root / "core/interfaces/src"
    sub = "kotlin/app/aaps/core/interfaces/aps"
    test = (d / "commonTest" / sub / "AutoIsfCycleTest.kt").read_text()
    plugin = (root / "plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt").read_text()
    yield """import kotlin.math.*
import app.aaps.core.interfaces.aps.*
import app.aaps.core.interfaces.aps.OapsProfileAutoIsf as ProfileRow
private const val clampLift = false
class Journal {
private val minute = 60000L
"""
    yield part(test, "    private val p =", "    @OptIn").replace("OapsProfileAutoIsf(", "ProfileRow(")
    yield part(src, "    private data class AisfWeights", "    private data class ProbeDecision")
    yield part(src, "private class Factors", "private data class Observation")
    head = part(src, "private class Reference", "        val dura05: Double")
    head = once(head, "class Reference", "class Logged")
    head = once(head, "    private val noLift", "    val reads = AutoIsfReadAudit()\n    private val noLift")
    yield head
    yield part(plugin, "            reads.begin {", "            variableSensitivity = autoISF(")
    yield "\n".join(l for l in part(plugin, "        val dura05: Double", "    fun loop_smb(").splitlines()
                    if not l.strip().startswith("consoleError.add("))
    yield "}"
    yield part(src, "private val arms", "private val appEngine")
    yield part(src, "private fun glucose(series:", "    val tests = linkedMapOf<String, Array<Fit>>()")
    yield (Path(__file__).parent / "journal.kt").read_text()


if __name__ == "__main__":
    print("\n".join(generate(Path(sys.argv[1]).read_text(), Path(sys.argv[2]))))
