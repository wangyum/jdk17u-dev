#!/bin/bash

# Script to build and run the Array Critical corruption tests

set -e

echo "=== Building Array Critical Corruption Tests ==="

# Find JDK and JAVA_HOME
if [ -z "$JAVA_HOME" ]; then
    echo "Error: JAVA_HOME is not set"
    exit 1
fi

echo "Using JAVA_HOME: $JAVA_HOME"

# Set up paths
TEST_DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD_DIR="$TEST_DIR/build"
mkdir -p "$BUILD_DIR"

# Detect OS and architecture
OS=$(uname -s)
ARCH=$(uname -m)

echo "OS: $OS"
echo "Architecture: $ARCH"

# Set platform-specific variables
if [ "$OS" = "Darwin" ]; then
    LIB_EXT="dylib"
    CC_FLAGS="-I$JAVA_HOME/include -I$JAVA_HOME/include/darwin -dynamiclib -o"
elif [ "$OS" = "Linux" ]; then
    LIB_EXT="so"
    CC_FLAGS="-I$JAVA_HOME/include -I$JAVA_HOME/include/linux -shared -fPIC -o"
else
    echo "Unsupported OS: $OS"
    exit 1
fi

# Compile native libraries
echo ""
echo "=== Compiling Native Libraries ==="

echo "Compiling libTestArrayCriticalDataCorruption.$LIB_EXT..."
gcc $CC_FLAGS "$BUILD_DIR/libTestArrayCriticalDataCorruption.$LIB_EXT" \
    "$TEST_DIR/libTestArrayCriticalDataCorruption.c"

echo "Compiling libTestSafepointInCriticalWindow.$LIB_EXT..."
gcc $CC_FLAGS "$BUILD_DIR/libTestSafepointInCriticalWindow.$LIB_EXT" \
    "$TEST_DIR/libTestSafepointInCriticalWindow.c"

# Compile native libraries (continued)
echo "Compiling libTestCompressionLibraryScenario.$LIB_EXT..."
gcc $CC_FLAGS "$BUILD_DIR/libTestCompressionLibraryScenario.$LIB_EXT" \
    "$TEST_DIR/libTestCompressionLibraryScenario.c"

# Compile Java files
echo ""
echo "=== Compiling Java Files ==="

javac -d "$BUILD_DIR" \
    "$TEST_DIR/TestArrayCriticalDataCorruption.java" \
    "$TEST_DIR/TestSafepointInCriticalWindow.java" \
    "$TEST_DIR/TestCompressionLibraryScenario.java"

# Set library path
export LD_LIBRARY_PATH="$BUILD_DIR:$LD_LIBRARY_PATH"
export DYLD_LIBRARY_PATH="$BUILD_DIR:$DYLD_LIBRARY_PATH"

echo ""
echo "=== Build Complete ==="
echo ""
echo "Native libraries: $BUILD_DIR"
echo ""
echo "=== Running Tests ==="
echo ""

# Function to run a test with specific GC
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

# Test 1: Basic corruption test with Shenandoah
if java -XX:+UseShenandoahGC -version >/dev/null 2>&1; then
    run_test "TestArrayCriticalDataCorruption" \
             "-Xmx512m -Xms512m -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=aggressive -XX:+UnlockDiagnosticVMOptions" \
             "Array Critical Data Corruption (Shenandoah Aggressive)"
else
    echo "Shenandoah GC not available, skipping Shenandoah tests"
fi

# Test 2: Basic corruption test with ZGC
if java -XX:+UseZGC -version >/dev/null 2>&1; then
    run_test "TestArrayCriticalDataCorruption" \
             "-Xmx512m -Xms512m -XX:+UseZGC -XX:ZCollectionInterval=0.001" \
             "Array Critical Data Corruption (ZGC Aggressive)"
else
    echo "ZGC not available, skipping ZGC tests"
fi

# Test 3: Basic corruption test with G1
run_test "TestArrayCriticalDataCorruption" \
         "-Xmx512m -Xms512m -XX:+UseG1GC -XX:G1PeriodicGCInterval=100" \
         "Array Critical Data Corruption (G1)"

# Test 4: Safepoint window test with Shenandoah
if java -XX:+UseShenandoahGC -version >/dev/null 2>&1; then
    run_test "TestSafepointInCriticalWindow" \
             "-Xmx256m -Xms256m -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=aggressive -XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=1" \
             "Safepoint in Critical Window (Shenandoah with forced safepoints)"
fi

# Test 5: Safepoint window test with ZGC
if java -XX:+UseZGC -version >/dev/null 2>&1; then
    run_test "TestSafepointInCriticalWindow" \
             "-Xmx256m -Xms256m -XX:+UseZGC -XX:ZCollectionInterval=0.001 -XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=1" \
             "Safepoint in Critical Window (ZGC with forced safepoints)"
fi

# Test 6: Compression scenario (most realistic)
echo ""
echo "=========================================="
echo "Running: Compression Library Scenario Test"
echo "=========================================="

if java -XX:+UseShenandoahGC -version >/dev/null 2>&1; then
    run_test "TestCompressionLibraryScenario" \
             "-Xmx256m -Xms256m -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=adaptive" \
             "Compression Library Scenario (Shenandoah)"
else
    run_test "TestCompressionLibraryScenario" \
             "-Xmx256m -Xms256m -XX:+UseG1GC" \
             "Compression Library Scenario (G1)"
fi

# Test 7: With GC logging enabled to see timing
if java -XX:+UseShenandoahGC -version >/dev/null 2>&1; then
    echo ""
    echo "=========================================="
    echo "Running: Detailed GC Logging Test"
    echo "=========================================="

    java -cp "$BUILD_DIR" \
         -Djava.library.path="$BUILD_DIR" \
         -Xmx256m -Xms256m \
         -XX:+UseShenandoahGC \
         -XX:ShenandoahGCHeuristics=aggressive \
         -Xlog:gc*=debug,safepoint=debug:file=$BUILD_DIR/gc.log \
         TestArrayCriticalDataCorruption || true

    echo "GC log written to: $BUILD_DIR/gc.log"
fi

echo ""
echo "=== All Tests Complete ==="
echo ""
echo "Check the output above for any CORRUPTION or MOVEMENT DETECTED messages"
echo ""
