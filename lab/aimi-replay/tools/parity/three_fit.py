"""Conservative alternative check for the 3-minute synthetic LOWER fixture."""
from pathlib import Path
import sys
import three_build
import build

if __name__ == "__main__":
    src = three_build.three(Path(sys.argv[1]))
    print(src[:src.index("            val points = Array(48)")])
    print((build.HERE / "three_fit.kt").read_text())
    print("}\nfun main() = Experiment().run()")
