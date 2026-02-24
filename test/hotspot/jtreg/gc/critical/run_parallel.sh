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

# Run TestSafepointInCriticalWindow with ParallelGC
run_test "TestSafepointInCriticalWindow" \
         "-Xmx256m -Xms256m -XX:+UseParallelGC -XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=1" \
         "Safepoint in Critical Window (ParallelGC)"

# Run TestArrayCriticalDataCorruption with ParallelGC
run_test "TestArrayCriticalDataCorruption" \
         "-Xmx512m -Xms512m -XX:+UseParallelGC" \
         "Array Critical Data Corruption (ParallelGC)"
