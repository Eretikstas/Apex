"""Generate full candidate and control records on the two fresh LOWER cohorts."""
from pathlib import Path
import sys
import build
from lower_build import once

if __name__ == "__main__":
    src = "\n".join(build.generate(Path(sys.argv[1]), ranges=True))
    print(once(src, "for (s in 0..11) rangeLog(s)", "for (s in 12..19) rangeLog(s)"))
