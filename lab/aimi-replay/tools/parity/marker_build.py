"""Read the intermediate BG factor in the original synthetic 401 experiment."""
import sys
from pathlib import Path
from build import part
from current_build import generate
from lower_build import once


def marker(root):
    src = generate(root)
    yield """import kotlin.math.*
private const val clampLift = false
class Marker {
private val minute = 60000L
private var cadence = 3
private val calculator = AppStatus()
"""
    yield part(src, "    private data class AisfWeights", "    private data class ProbeDecision")
    yield once(part(src, "private class Factors", "private data class Observation"),
               "private val autoIsfFactors", "val autoIsfFactors")
    yield part(src, "private val arms", "private val appEngine")
    yield part(src, "private fun glucose(series:", "    val tests = linkedMapOf<String, Array<Fit>>()")
    yield """    val target = 100.0
    val tests = linkedMapOf<String, Array<Probe>>()"""
    yield part(src, "    for (stream in 0 until 24) {", "            val times = readings.map")
    yield (Path(__file__).parent / "marker.kt").read_text()


if __name__ == "__main__":
    print("\n".join(marker(Path(sys.argv[1]))))
