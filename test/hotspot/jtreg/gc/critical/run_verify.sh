#!/bin/bash
set -e
TEST_DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD_DIR="$TEST_DIR/build"
export LD_LIBRARY_PATH="$BUILD_DIR:$LD_LIBRARY_PATH"
export DYLD_LIBRARY_PATH="$BUILD_DIR:$DYLD_LIBRARY_PATH"

run_test() {
    local TEST_CLASS=$1
    local GC_FLAGS=$2
    local TEST_NAME=$3
    echo ""
    echo "=========================================="
    echo "Running: $TEST_NAME"
    echo "GC Flags: $GC_FLAGS"
    echo "=========================================="
    java -cp "$BUILD_DIR" \
         -Djava.library.path="$BUILD_DIR" \
         $GC_FLAGS \
         $TEST_CLASS || true
    echo ""
}

# 1. Run TestArrayCriticalDataCorruption with Shenandoah (fixed flag)
if java -XX:+UseShenandoahGC -version >/dev/null 2>&1; then
    run_test "TestArrayCriticalDataCorruption" \
             "-Xmx512m -Xms512m -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=aggressive -XX:+UnlockDiagnosticVMOptions" \
             "Array Critical Data Corruption (Shenandoah Aggressive)"
fi

# 2. Run TestSafepointInCriticalWindow with ZGC (known to pass basic test, let's try this advanced one)
if java -XX:+UseZGC -version >/dev/null 2>&1; then
    run_test "TestSafepointInCriticalWindow" \
             "-Xmx256m -Xms256m -XX:+UseZGC -XX:ZCollectionInterval=0.001 -XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=1" \
             "Safepoint in Critical Window (ZGC)"
fi

# 3. Run TestSafepointInCriticalWindow with Shenandoah
if java -XX:+UseShenandoahGC -version >/dev/null 2>&1; then
    run_test "TestSafepointInCriticalWindow" \
             "-Xmx256m -Xms256m -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=aggressive -XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=1" \
             "Safepoint in Critical Window (Shenandoah)"
fi

# 4. Run TestArrayCriticalDataCorruption with ParallelGC
run_test "TestArrayCriticalDataCorruption" \
         "-Xmx512m -Xms512m -XX:+UseParallelGC" \
         "Array Critical Data Corruption (ParallelGC)"

# 5. Run TestSafepointInCriticalWindow with ParallelGC
run_test "TestSafepointInCriticalWindow" \
         "-Xmx256m -Xms256m -XX:+UseParallelGC -XX:GuaranteedSafepointInterval=1" \
         "Safepoint in Critical Window (ParallelGC)"
