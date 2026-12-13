# Synthetic AutoISF signal parity

Offline Kotlin/JVM experiment. No phone, archive, network, replay dispatch or pump integration.
Use a checkout of this lab revision with the replay sources as of
38952799c2ef7f108a0f0d01861ae93184d5b984 and a second Apex checkout at
689aa356b4abe9219b699f522d52cb43a2197cb8 as APP. The generator verifies
Git blob IDs for all 19 extracted files before printing usable source.
Run from lab/aimi-replay with Python 3, Kotlin 2.4.0 and JDK 21.

```sh
set -eu
: "${APP:?set APP to the pinned application checkout}"
work=$(mktemp -d)
python3 -B tools/parity/build.py "$APP" > "$work/Pathcheck.kt"
kotlinc "$work/Pathcheck.kt" -include-runtime -d "$work/check.jar"
java -Duser.timezone=UTC -Xmx1g -jar "$work/check.jar" > "$work/run.txt"
python3 -B tools/parity/review.py "$work/run.txt"
cmp "$work/run.txt" results/parity-689aa356.txt
python3 -B -m unittest discover -s tools
```

The recorded run used K2JVMCompiler and the matching stdlib from Gradle 9.7.1.
The generator extracts functions from both checkouts. Android types, storage and
logging are adapted locally. Filter state is retained per stream only. Both engines
use the same replay profile wrapper, synthetic history and command projection.
The reference plugin computes variable sensitivity before calling the engine.
The test-only engine changes one short-temp line. Neither checkout is patched.

Each series line contains sparse counters (omitted differences are zero).
Each arm line records series, mode, scenario, visible ticks, correct and wrong
unique one-tick guesses, supporting streams, whole-series decision and reason.
A pair can be a unique one-tick guess. Only single labels qualify for the
whole-series decision. See the [report](../../results/signal-parity-689aa356.md)
for denominators and scope. The tests check the saved fixture. Regenerate and
compare to check the Kotlin implementation.

## Single observed log on a fixed profile

Use the same pinned checkouts and environment. The default experiment stays unchanged.
The optional single-log fixture shares the input adapter and reference implementation,
but its fit receives only a single observation and the simulated alternatives.
From the same directory with APP and work set as above:

```sh
python3 -B tools/parity/build.py "$APP" --single-log > "$work/Single.kt"
kotlinc "$work/Single.kt" -include-runtime -d "$work/single.jar"
java -Duser.timezone=UTC -Xmx1g -jar "$work/single.jar" > "$work/single.txt"
python3 -B tools/parity/single_review.py "$work/single.txt"
cmp "$work/single.txt" results/single-log-689aa356.txt
```

Fields are series, mode, scenario, retained observations, streams with changed
commands in the first and second blocks, remaining hypotheses, answer and reason.
Modes cmd and gap use two command channels. Modes isf and both also use the
reference sensitivity. Modes gap and both skip missing records and censor each
affected stream after its simulated sensor interruption. The checker verifies
completeness and monotonicity of the candidate count under evidence removal.
See [results](../../results/single-log-689aa356.md) for limitations.

## LOWER and HIGHER evidence across fixed batches

With the same pinned snapshots and environment:

```sh
python3 -B tools/parity/build.py "$APP" --ranges > "$work/Ranges.kt"
kotlinc "$work/Ranges.kt" -include-runtime -d "$work/ranges.jar"
java -Duser.timezone=UTC -Xmx1g -jar "$work/ranges.jar" > "$work/ranges.txt"
python3 -B tools/parity/range_review.py "$work/ranges.txt"
cat results/ranges-{0,1,2}-689aa356.txt | cmp - "$work/ranges.txt"
python3 -B -m unittest discover -s tools
```

The mode reuses the single-log generator with a separate collector. Series 0–3
replicate the previous inputs. Series 4–7 and 8–11 extend the same synthetic
family without selecting records by response. Files are in that order. Each
line stores series, mode, scenario and two 12-stream blocks. The colon-separated
block fields are retained observations, streams with a visible response,
changed sensitivity ticks, changed command ticks, and compatible alternatives
(comma-separated, dot for none). Sensitivity counters are diagnostic only.
Only the supplied mode's candidate set and visible stream count enter the fit.

Four disjoint series form one fixed batch group. Require each series to exclude
the baseline, both halves to support the same unique single label independently,
and command effects on three or more distinct streams per half. Contradictions
and missing batches veto the decision. Static synthetic profile identity is
guaranteed by construction. Do not concatenate unrelated histories.

The strict scorer additionally requires each series to identify that same single
label when its two blocks are combined. For a stress test, a second parameter is
introduced in exactly one series. The pooled comparator omits only this last
local check. Its false selections are counted separately.

## LOWER signal loss audit

Use the same pinned snapshots and environment. The generator inserts diagnostic
assignments into the temporary application copy. It reuses the single-log
profile, inputs, filters and missing-record masks. It checks every application
result against the isolated replay (sensitivity and projection within 1e-8,
rate, duration and units exactly). A mismatch terminates the fixture.

```sh
python3 -B tools/parity/lower_build.py "$APP" > "$work/Lower.kt"
kotlinc "$work/Lower.kt" -include-runtime -d "$work/lower.jar"
java -Duser.timezone=UTC -Xmx1g -jar "$work/lower.jar" > "$work/lower.txt"
python3 -B tools/parity/lower_review.py results
cmp "$work/lower.txt" results/lower-689aa356.txt
python3 -B -m unittest discover -s tools
```

Fields are series, LOWER label, half, retained or omitted observations, distinct
streams changing the five-minute projection, distinct streams changing the
projection or raw duration/rate, then sparse counters. Never sum stream counts
across kept and lost rows: they can overlap. Branch codes are the two return
line numbers in the pinned app engine, only for ticks with changed sensitivity.
Each tick enters one category in the order specified in lower.kt. If several
internal quantities differ, the first matching diagnostic takes precedence.
durationOnly denotes a duration difference invisible in the projection.
No influence on any other scorer. See [report](../../results/lower-689aa356.md).

Rebuild the two additional candidate files with the unmodified range collector
on series 12–19. The archived results allow running the Python checks without
Kotlin. Both candidate files are required for lower_review.py.

```sh
python3 -B tools/parity/lower_holdout.py "$APP" > "$work/Holdout.kt"
kotlinc "$work/Holdout.kt" -include-runtime -d "$work/holdout.jar"
java -Duser.timezone=UTC -Xmx1g -jar "$work/holdout.jar" > "$work/holdout.txt"
cat results/ranges-{3,4}-689aa356.txt | cmp - "$work/holdout.txt"
```

The retrospective comparison changes only the diagnostic support counts for
known LOWER cases. It uses the same candidate sets and rejection rules as the
range experiment with sensitivity and missing records. The control bound
stress-tests all existing vetoes with support assumed everywhere. No control
duration measurement is inferred. This is not a new therapy policy.

## Three-minute loop interval

A distinct experiment, not a rescaling of the five-minute counts. Same pinned
sources and environment. These runs score LOWER only. No timing settings on
any device are read or changed.

```sh
python3 -B tools/parity/three_build.py "$APP" > "$work/Three.kt"
python3 -B tools/parity/three_fit.py "$APP" > "$work/Fit.kt"
kotlinc "$work/Three.kt" -include-runtime -d "$work/three.jar"
kotlinc "$work/Fit.kt" -include-runtime -d "$work/fit.jar"
java -Duser.timezone=UTC -Xmx1g -jar "$work/three.jar" > "$work/three.txt"
java -Duser.timezone=UTC -Xmx1g -jar "$work/fit.jar" > "$work/fit.txt"
cmp "$work/three.txt" results/three-689aa356.txt
cmp "$work/fit.txt" results/three-fit-689aa356.txt
python3 -B tools/parity/three_review.py results
python3 -B -m unittest discover -s tools
```

The observation window is [60,420) minutes. Decisions are evaluated every
three minutes and the rate projection covers three minutes. The minute input,
rolling five-minute samples, five-minute delta units, prediction array spacing
and synthetic SMB interval are preserved. The filter warms up at minutes
6,9,...,57. The missing-record pattern uses clock slots, not loop ordinals.
There is no delivery feedback or persistent active temporary rate.

The second executable intersects 129 rival sensitivity trajectories per
12-stream block. The fields are series, scenario, side, retained ticks and
compatible labels. A rival that survives the sensitivity-only check can veto
a decision even if commands would distinguish it. The generator verifies
that the seeded label survived for every prefix but does not insert it.
The two diagnostic projections use exactly the same survivor sets. Do not
reuse five-minute control counts as three-minute validation.
