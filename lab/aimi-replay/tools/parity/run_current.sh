#!/usr/bin/env bash
# Offline synthetic regression. Run from lab/aimi-replay.
set -eu
: "${APP:?checkout at f47d58ba}"
: "${AUDIT:?checkout of the diagnostic branch}"
: "${LIB:?Gradle 9.7.1 lib directory}"
: "${SER:?Kotlin serialization compiler plugin embeddable 2.4.0 jar}"
work=$(mktemp -d)
echo "$work"
core="$AUDIT/core/interfaces/src"
sub=kotlin/app/aaps/core/interfaces/aps
cp="$LIB/kotlin-stdlib-2.4.0.jar:$LIB/kotlinx-serialization-core-jvm-1.11.0.jar:$LIB/kotlinx-serialization-json-jvm-1.11.0.jar"
python3 -B tools/parity/current_build.py "$APP" > "$work/Current.kt"
java -cp "$LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -cp "$LIB/kotlin-stdlib-2.4.0.jar" "$work/Current.kt" -d "$work/current.jar"
cp="$work/current.jar:$cp"
for mode in current clamp; do
    clamp=false
    if [ "$mode" = clamp ]; then clamp=true; fi
    java -Duser.timezone=UTC -DclampLift="$clamp" -Xmx1g -cp "$cp" CurrentKt 3 5 4 2 1 > "$work/$mode.txt"
    cmp "$work/$mode.txt" "results/$mode-f47d58ba.txt"
    python3 -B tools/parity/current_review.py "$work/$mode.txt"
done
python3 -B tools/parity/journal_build.py "$work/Current.kt" "$AUDIT" > "$work/Journal.kt"
# Call the same commonTest method directly without a JUnit runner.
sed '/import kotlin.test.Test/d; /@Test/d' "$core/commonTest/$sub/AutoIsfCycleTest.kt" > "$work/AutoIsfCycleTest.kt"
java -cp "$LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -Xplugin="$SER" -cp "$cp" "$core/commonMain/$sub/AutoIsfCycle.kt" \
    "$core/commonMain/$sub/OapsProfileAutoIsf.kt" "$work/AutoIsfCycleTest.kt" "$work/Journal.kt" -d "$work/Journal.jar"
java -Xmx1g -cp "$work/Journal.jar:$cp" JournalKt > "$work/journal.txt"
cmp "$work/journal.txt" results/journal-f47d58ba.txt
python3 -B -m unittest discover -s tools
python3 -B tools/parity/history_build.py "$AUDIT" > "$work/History.kt"
historycp="$work/Journal.jar:$LIB/kotlin-stdlib-2.4.0.jar:$LIB/kotlinx-serialization-core-jvm-1.11.0.jar"
java -cp "$LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -cp "$historycp" "$work/History.kt" -d "$work/history.jar"
java -cp "$work/history.jar:$historycp" HistoryKt
