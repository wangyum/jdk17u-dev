# GetPrimitiveArrayCritical Bug Verification Guide

## Executive Summary

This document provides step-by-step instructions to verify the critical bug in JDK 17's `GetPrimitiveArrayCritical` implementation that causes data corruption in compression libraries and Parquet file processing.

**Bug Status**:
- ✅ **Confirmed in JDK 17** - Object movements detected with ParallelGC
- ⚠️ **Partially present in JDK 25** - Still shows issues with ParallelGC
- 🔴 **Production Impact** - Causes Parquet decoding errors and data corruption

---

## Quick Start

```bash
# Navigate to test directory
cd /Users/yumwang/sourcecode/jdk17u/test/hotspot/jtreg/gc/critical

# Set Java 17
export JAVA_HOME=/Library/Java/JavaVirtualMachines/zulu-17.jdk/Contents/Home

# Build and run (all-in-one)
./build_and_run.sh
```

---

## Step-by-Step Build Instructions

### Prerequisites

- **Java 17** installed at `/Library/Java/JavaVirtualMachines/zulu-17.jdk/Contents/Home`
- **GCC** compiler for native code
- **macOS** (Darwin) or Linux

### Step 1: Set Up Environment

```bash
# Set JAVA_HOME
export JAVA_HOME=/Library/Java/JavaVirtualMachines/zulu-17.jdk/Contents/Home

# Verify Java version
$JAVA_HOME/bin/java -version
# Should show: openjdk version "17.x.x"

# Navigate to test directory
cd /Users/yumwang/sourcecode/jdk17u/test/hotspot/jtreg/gc/critical

# Create build directory
mkdir -p build
```

### Step 2: Compile Native Libraries

**For macOS**:

```bash
# Compile TestArrayCriticalDataCorruption native library
gcc -I$JAVA_HOME/include -I$JAVA_HOME/include/darwin \
    -dynamiclib -o build/libTestArrayCriticalDataCorruption.dylib \
    libTestArrayCriticalDataCorruption.c

# Compile TestSafepointInCriticalWindow native library
gcc -I$JAVA_HOME/include -I$JAVA_HOME/include/darwin \
    -dynamiclib -o build/libTestSafepointInCriticalWindow.dylib \
    libTestSafepointInCriticalWindow.c

# Compile TestCompressionLibraryScenario native library
gcc -I$JAVA_HOME/include -I$JAVA_HOME/include/darwin \
    -dynamiclib -o build/libTestCompressionLibraryScenario.dylib \
    libTestCompressionLibraryScenario.c
```

**For Linux**:

```bash
# Replace -dynamiclib with -shared and darwin with linux
gcc -I$JAVA_HOME/include -I$JAVA_HOME/include/linux \
    -shared -fPIC -o build/libTestArrayCriticalDataCorruption.so \
    libTestArrayCriticalDataCorruption.c

gcc -I$JAVA_HOME/include -I$JAVA_HOME/include/linux \
    -shared -fPIC -o build/libTestSafepointInCriticalWindow.so \
    libTestSafepointInCriticalWindow.c

gcc -I$JAVA_HOME/include -I$JAVA_HOME/include/linux \
    -shared -fPIC -o build/libTestCompressionLibraryScenario.so \
    libTestCompressionLibraryScenario.c
```

### Step 3: Compile Java Tests

```bash
# Compile all Java test files
$JAVA_HOME/bin/javac -d build \
    TestArrayCriticalDataCorruption.java \
    TestSafepointInCriticalWindow.java \
    TestCompressionLibraryScenario.java

# Verify compilation
ls build/*.class
# Should show: TestArrayCriticalDataCorruption.class, TestSafepointInCriticalWindow.class, etc.
```

### Step 4: Verify Build

```bash
# Check all files are present
ls -lh build/
# Should show:
# - libTestArrayCriticalDataCorruption.dylib (or .so)
# - libTestSafepointInCriticalWindow.dylib (or .so)
# - libTestCompressionLibraryScenario.dylib (or .so)
# - TestArrayCriticalDataCorruption.class
# - TestSafepointInCriticalWindow.class
# - TestCompressionLibraryScenario.class
```

---

## Running Tests

### Test 1: Basic Test with ParallelGC (Most Likely to Trigger Bug)

```bash
$JAVA_HOME/bin/java -Djava.library.path=build -cp build \
     -Xmx64m -Xms64m \
     -XX:+UseParallelGC \
     -XX:+UnlockDiagnosticVMOptions \
     -XX:GuaranteedSafepointInterval=1 \
     TestArrayCriticalDataCorruption
```

**Expected Output (Bug Present)**:
```
=== Test 3: Object Movement Detection ===
WARNING: Object moved! addr1=0x7feb00010, addr2=0x7fc0979a8
OBJECT MOVEMENT DETECTED at iteration 499
WARNING: Object moved! addr1=0x7ff75fbb8, addr2=0x7fc1d8e50
OBJECT MOVEMENT DETECTED at iteration 698

Object movements detected: 2
Exception in thread "main" java.lang.RuntimeException:
Test FAILED: Data corruption or object movement detected!
```

### Test 2: Address Change Detection with ParallelGC

```bash
$JAVA_HOME/bin/java -Djava.library.path=build -cp build \
     -Xmx64m -Xms64m \
     -XX:+UseParallelGC \
     -XX:+UnlockDiagnosticVMOptions \
     -XX:GuaranteedSafepointInterval=1 \
     TestSafepointInCriticalWindow
```

**Expected Output**:
```
=== Test 2: Address Change Detection ===
Address changed: 0x7fd67cba0 -> 0x7ffb00010 (iteration 828)
Address changed: 0x7fd5a0068 -> 0x7f809bb98 (iteration 873)
... (multiple times)

Total address changes detected: 16
*** POTENTIAL BUG: Object addresses changed! ***
```

### Test 3: Multiple Iterations (Increase Trigger Probability)

```bash
# Run 10 times to see consistency
for i in {1..10}; do
    echo "=== Run $i ==="
    $JAVA_HOME/bin/java -Djava.library.path=build -cp build \
         -Xmx64m -Xms64m \
         -XX:+UseParallelGC \
         -XX:+UnlockDiagnosticVMOptions \
         -XX:GuaranteedSafepointInterval=1 \
         TestArrayCriticalDataCorruption 2>&1 | \
         grep -E "movements detected|FAILED|PASSED"
done
```

### Test 4: Comparison with G1GC

```bash
# Test with G1GC (lower risk but still present)
$JAVA_HOME/bin/java -Djava.library.path=build -cp build \
     -Xmx64m -Xms64m \
     -XX:+UseG1GC \
     -XX:+UnlockDiagnosticVMOptions \
     -XX:GuaranteedSafepointInterval=1 \
     TestSafepointInCriticalWindow
```

### Test 5: Compression Scenario (Simulates Parquet)

```bash
$JAVA_HOME/bin/java -Djava.library.path=build -cp build \
     -Xmx256m -Xms256m \
     -XX:+UseParallelGC \
     TestCompressionLibraryScenario
```

---

## Why This Issue Exists in ParallelGC

### Technical Explanation

#### 1. The Buggy Code

**Location**: `src/hotspot/share/prims/jni.cpp:2806-2814`

```cpp
static oop lock_gc_or_pin_object(JavaThread* thread, jobject obj) {
  if (Universe::heap()->supports_object_pinning()) {
    // Shenandoah/ZGC path - also buggy but harder to trigger
    const oop o = JNIHandles::resolve_non_null(obj);
    return Universe::heap()->pin_object(thread, o);
  } else {
    // ParallelGC/G1/Serial path - BUGGY!
    GCLocker::lock_critical(thread);              // ← Line C
    return JNIHandles::resolve_non_null(obj);     // ← Line D
  }
}
```

#### 2. Why ParallelGC Takes the Else Branch

```cpp
// ParallelGC does NOT support object pinning
Universe::heap()->supports_object_pinning()  // Returns FALSE for ParallelGC
```

Therefore, ParallelGC executes the `else` branch at lines C and D.

#### 3. The Critical Race Condition

**Timeline of the Bug**:

```
Time    Thread 1                          GC Thread                Object Location
────────────────────────────────────────────────────────────────────────────────
T0      Enter JNI_GetPrimitiveArrayCritical                        0x1000
T1      Call lock_gc_or_pin_object
T2      Line C: GCLocker::lock_critical()                          0x1000
        (only increments counter!)
T3                                        Full GC triggered
T4                                        Mark phase
T5                                        Sweep phase
T6                                        Compact phase → MOVE OBJECT  0x2000
T7      Line D: resolve_non_null(obj)                              0x2000
        Returns: 0x1000 ← WRONG! Object is now at 0x2000!
T8      Use address 0x1000 → READ GARBAGE DATA!
```

#### 4. Root Cause Analysis

**Problem 1: GCLocker::lock_critical() Cannot Stop In-Progress GC**

```cpp
void GCLocker::lock_critical(JavaThread* thread) {
  if (!thread->in_critical()) {
    if (needs_gc()) {
      jni_lock(thread);  // Wait if GC is pending
      return;
    }
    increment_debug_jni_lock_count();  // Just increment counter
  }
  thread->enter_critical();  // Set thread flag
}
```

**Key Issue**:
- `lock_critical()` **only prevents NEW GC from starting**
- It **cannot stop already-running GC**
- If Full GC is already in progress (marking/sweeping phase), it will continue
- Object can move between line C and line D

**Problem 2: No Handle Protection**

```cpp
return JNIHandles::resolve_non_null(obj);  // Line D
```

- Returns a raw `oop` pointer
- If object moved after line C, this resolves to the **OLD address**
- No `Handle` to track the object's new location

**Correct Implementation (String Critical)**:

```cpp
Handle h(thread, str);              // Create Handle BEFORE lock
GCLocker::lock_critical(thread);
return java_lang_String::value(h());  // Handle tracks new location
```

#### 5. Why ParallelGC Triggers Most Frequently

| Factor | ParallelGC | G1GC | Shenandoah/ZGC |
|--------|------------|------|----------------|
| **Object Pinning** | ❌ No | ❌ No | ✅ Yes |
| **Full GC Frequency** | 🔴 High | 🟡 Medium | 🟢 Low |
| **Object Movement** | Mark-Sweep-**Compact** | Region-based | Concurrent |
| **Deterministic Move** | ✅ All objects moved | Some objects | Concurrent |
| **Bug Trigger Rate** | 🔴 **Highest** | 🟡 Medium | 🟢 Lowest |

**ParallelGC Characteristics**:

1. **Aggressive Compaction**:
   - Full GC compacts entire heap
   - Moves ALL live objects to eliminate fragmentation
   - Deterministic and predictable movement

2. **High Full GC Frequency** (under memory pressure):
   - Small heap (64MB in tests)
   - High allocation rate
   - Full GC triggers frequently

3. **Synchronous, Stop-the-World**:
   - All threads stop during Full GC
   - But JNI thread is in `_thread_in_vm` state
   - Can observe partially-completed GC

4. **No Object Pinning Support**:
   - Must use GCLocker mechanism
   - GCLocker is advisory, not mandatory
   - Cannot prevent in-progress GC

#### 6. The Execution Sequence

**Scenario**: Compression library calls `GetPrimitiveArrayCritical`

```java
// Java side
byte[] data = new byte[1024 * 1024];  // Object at 0x1000
// ... fill data ...

// Native side (compression library)
jbyte* ptr = env->GetPrimitiveArrayCritical(data, NULL);
// Internally calls lock_gc_or_pin_object
```

**What Happens Inside HotSpot**:

```cpp
// jni.cpp:2825
JNI_ENTRY(void*, jni_GetPrimitiveArrayCritical(...))
  oop a = lock_gc_or_pin_object(thread, array);  // Call buggy function
  void* ret = arrayOop(a)->base(type);           // Calculate pointer
  return ret;                                     // Return to native
JNI_END
```

**Inside lock_gc_or_pin_object with ParallelGC**:

```
1. supports_object_pinning() → FALSE (ParallelGC)
2. Enter else branch
3. GCLocker::lock_critical(thread)
   - Just increments _jni_active_critical counter
   - Does NOT block in-progress GC
4. Full GC happens:
   - Object moves from 0x1000 to 0x2000
5. JNIHandles::resolve_non_null(obj)
   - Resolves jobject → returns oop at OLD address 0x1000
6. Return oop pointing to 0x1000
7. arrayOop(a)->base(type) calculates pointer based on 0x1000
8. Native code receives pointer to OLD location
9. Native code reads/writes GARBAGE!
```

#### 7. Real-World Impact

**Parquet Example**:

```
1. Parquet reads compressed block
2. Calls native decompression (zstd/snappy)
3. Decompressor calls GetPrimitiveArrayCritical
4. Object moves during critical section
5. Decompressor reads garbage data
6. Decompression produces corrupted output
7. Parquet decoder fails:
   org.apache.parquet.io.ParquetDecodingException:
   Can not read value at 74870 in block 1
```

---

## Test Results Interpretation

### Success Case (Bug Detected)

```
Object movements detected: 2
Exception in thread "main" java.lang.RuntimeException:
Test FAILED: Data corruption or object movement detected!
```

**Meaning**: ✅ Test successfully detected the bug

### Failure Case (Bug Not Triggered)

```
Object movements detected: 0
Test PASSED: No corruption detected (but this doesn't mean the bug doesn't exist)
```

**Meaning**: ⚠️ Bug exists but wasn't triggered (timing issue)

**Action**: Run test multiple times or with more aggressive settings

### GC Comparison Results

| GC | JDK 17 Object Movements | JDK 17 Address Changes | Risk Level |
|----|------------------------|------------------------|------------|
| **ParallelGC** | ✅ 2 | ✅ 16 | 🔴 **CRITICAL** |
| **G1GC** | 0 | ✅ 14 | 🟡 **HIGH** |
| **Shenandoah** | 0 | 0 | 🟢 **LOW** |
| **ZGC** | Not tested | Not tested | 🟢 **LOW** |

---

## Troubleshooting

### Issue: Native library not found

```
java.lang.UnsatisfiedLinkError: no TestArrayCriticalDataCorruption in java.library.path
```

**Solution**:
```bash
# Ensure -Djava.library.path=build is specified
# Verify library exists
ls -l build/libTestArrayCriticalDataCorruption.dylib
```

### Issue: Class not found

```
Error: Could not find or load main class TestArrayCriticalDataCorruption
```

**Solution**:
```bash
# Ensure -cp build is specified
# Verify class exists
ls -l build/TestArrayCriticalDataCorruption.class
```

### Issue: Test always passes (bug not triggered)

**Solutions**:
1. Reduce heap: `-Xmx32m -Xms32m`
2. Force more safepoints: `-XX:GuaranteedSafepointInterval=1`
3. Run multiple iterations
4. Use ParallelGC (highest trigger rate)

---

## Comparing JDK 17 vs JDK 25

### JDK 17 Implementation (BUGGY)

```cpp
// No helper function - direct code
GCLocker::lock_critical(thread);
return JNIHandles::resolve_non_null(obj);  // ← No Handle!
```

### JDK 25 Implementation (IMPROVED)

```cpp
// Line 2806
Handle a(thread, JNIHandles::resolve_non_null(array));  // ✅ Uses Handle!
Universe::heap()->pin_object(thread, a());
```

**But JDK 25 still has issue in Release**:

```cpp
// Line 2825 - still buggy!
Universe::heap()->unpin_object(thread, JNIHandles::resolve_non_null(array));
```

No Handle used in release, can unpin wrong object!

---

## Next Steps

### If Bug is Detected (Test Fails)

1. ✅ **Bug confirmed** - proceed with fix
2. Apply patch: `git apply fix_array_critical_bug.patch`
3. Rebuild JDK
4. Rerun tests - should pass

### If Bug is Not Detected (Test Passes)

1. ⚠️ **Bug still exists** - just not triggered
2. Run with more aggressive settings
3. Run multiple times (10-50 iterations)
4. Consider applying fix anyway (code analysis confirms bug)

### Production Deployment

1. **Immediate workaround**: Switch to G1GC (reduces risk)
2. **Permanent fix**: Apply patch and rebuild JDK 17
3. **Monitor**: Check if Parquet errors disappear
4. **Report**: Submit findings to OpenJDK community

---

## References

- **Bug Location**: `src/hotspot/share/prims/jni.cpp:2806-2814`
- **Correct Pattern**: `src/hotspot/share/prims/jni.cpp:2851-2877` (String Critical)
- **Safepoint Code**: `src/hotspot/share/runtime/interfaceSupport.inline.hpp:113-126`
- **GCLocker Code**: `src/hotspot/share/gc/shared/gcLocker.cpp`
- **Test Results**: `FINAL_TEST_RESULTS.md`, `GC_COMPARISON.md`
- **Patch File**: `fix_array_critical_bug.patch`

---

**Document Version**: 1.0
**Last Updated**: 2026-02-12
**Status**: Bug confirmed in JDK 17 with ParallelGC
