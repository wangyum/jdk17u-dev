/*
 * Copyright (c) 2024, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 */

#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef _WIN32
#include <windows.h>
#define SLEEP_MS(ms) Sleep(ms)
#else
#include <unistd.h>
#define SLEEP_MS(ms) usleep((ms) * 1000)
#endif

/*
 * Calculate checksum of byte array
 */
static jlong calculate_checksum(jbyte* data, jint length) {
    jlong checksum = 0;
    for (jint i = 0; i < length; i++) {
        checksum = checksum * 31 + (data[i] & 0xFF);
    }
    return checksum;
}

/*
 * This simulates what compression libraries do:
 * 1. GetPrimitiveArrayCritical to get direct pointer
 * 2. Process data (simulated by checksum calculation)
 * 3. ReleasePrimitiveArrayCritical
 *
 * The bug: Between GetPrimitiveArrayCritical resolving the jobject to oop
 * and actually pinning it, a GC could move the object, causing us to:
 * - Pin the wrong memory location
 * - Read corrupted data
 */
JNIEXPORT jlong JNICALL
Java_TestArrayCriticalDataCorruption_processArrayCritical(JNIEnv *env, jclass cls,
                                                           jbyteArray input,
                                                           jbyteArray output,
                                                           jint length,
                                                           jboolean slowPath) {
    jbyte *inputPtr = NULL;
    jbyte *outputPtr = NULL;
    jlong checksum = 0;

    /* Get critical pointers - this is where the bug could manifest */
    inputPtr = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
    if (inputPtr == NULL) {
        fprintf(stderr, "Failed to get input critical pointer\n");
        return -1;
    }

    outputPtr = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
    if (outputPtr == NULL) {
        (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);
        fprintf(stderr, "Failed to get output critical pointer\n");
        return -1;
    }

    /*
     * Now we're in "critical section" - GC should not move objects
     * BUT: if the object was moved BEFORE pinning (due to safepoint
     * between resolve and pin), we'll be reading garbage!
     */

    if (slowPath) {
        /* Slow path: do extra work to increase window for GC */
        volatile int dummy = 0;
        for (int i = 0; i < 100000; i++) {
            dummy += i;
        }
    }

    /* Calculate checksum - if data is corrupted, checksum will be wrong */
    checksum = calculate_checksum(inputPtr, length);

    /* Copy data to output (what compression would do) */
    memcpy(outputPtr, inputPtr, length);

    /* Release critical sections */
    (*env)->ReleasePrimitiveArrayCritical(env, output, outputPtr, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);

    return checksum;
}

/*
 * Version with explicit delay to make the race window larger
 */
JNIEXPORT jlong JNICALL
Java_TestArrayCriticalDataCorruption_processArrayCriticalWithDelay(JNIEnv *env, jclass cls,
                                                                    jbyteArray input,
                                                                    jbyteArray output,
                                                                    jint length,
                                                                    jint delayMs) {
    jbyte *inputPtr = NULL;
    jbyte *outputPtr = NULL;
    jlong checksum = 0;

    /* Get critical pointer */
    inputPtr = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
    if (inputPtr == NULL) {
        return -1;
    }

    outputPtr = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
    if (outputPtr == NULL) {
        (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);
        return -1;
    }

    /*
     * Simulate compression work with delay
     * This increases the chance that a concurrent GC will try to move
     * the object while we're in the critical section
     */
    SLEEP_MS(delayMs);

    /* Calculate checksum */
    checksum = calculate_checksum(inputPtr, length);

    /* Copy data */
    memcpy(outputPtr, inputPtr, length);

    /* Release */
    (*env)->ReleasePrimitiveArrayCritical(env, output, outputPtr, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);

    return checksum;
}

/*
 * This method tries to detect if an object moved during critical section
 * by capturing the address before/after and comparing
 */
JNIEXPORT jboolean JNICALL
Java_TestArrayCriticalDataCorruption_detectObjectMovement(JNIEnv *env, jclass cls,
                                                           jbyteArray array) {
    jbyte *ptr1 = NULL;
    jbyte *ptr2 = NULL;
    jboolean moved = JNI_FALSE;

    /* First access - get the address */
    ptr1 = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
    if (ptr1 == NULL) {
        return JNI_FALSE;
    }

    /* Save the first byte value and address */
    jbyte firstByte = ptr1[0];
    void* addr1 = (void*)ptr1;

    /* Release */
    (*env)->ReleasePrimitiveArrayCritical(env, array, ptr1, JNI_ABORT);

    /*
     * Small delay and some allocations to encourage GC
     * If a GC happens here and moves the object, the next
     * GetPrimitiveArrayCritical will return a different address
     */
    volatile int dummy = 0;
    for (int i = 0; i < 1000; i++) {
        dummy += i;
    }

    /* Second access - get the address again */
    ptr2 = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
    if (ptr2 == NULL) {
        return JNI_FALSE;
    }

    void* addr2 = (void*)ptr2;

    /* Check if address changed - indicates object was moved */
    if (addr1 != addr2) {
        fprintf(stderr, "WARNING: Object moved! addr1=%p, addr2=%p\n", addr1, addr2);
        moved = JNI_TRUE;
    }

    /* Also check if data is still consistent */
    if (ptr2[0] != firstByte) {
        fprintf(stderr, "WARNING: Data corrupted! first byte changed from %d to %d\n",
                firstByte, ptr2[0]);
        moved = JNI_TRUE; /* Report as movement since data is inconsistent */
    }

    /* Release */
    (*env)->ReleasePrimitiveArrayCritical(env, array, ptr2, JNI_ABORT);

    return moved;
}

/*
 * Alternative test that holds critical section for longer
 * and tries to detect corruption within a single critical section
 */
JNIEXPORT jboolean JNICALL
Java_TestArrayCriticalDataCorruption_detectInternalCorruption(JNIEnv *env, jclass cls,
                                                               jbyteArray array,
                                                               jint iterations) {
    jbyte *ptr = NULL;
    jboolean corrupted = JNI_FALSE;

    /* Get critical pointer */
    ptr = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
    if (ptr == NULL) {
        return JNI_FALSE;
    }

    /* Save initial checksum */
    jint length = (*env)->GetArrayLength(env, array);
    jlong initialChecksum = calculate_checksum(ptr, length);

    /*
     * Do some work and periodically re-check checksum
     * If the object was moved incorrectly, the pointer might
     * now point to garbage and checksum would change
     */
    for (int i = 0; i < iterations; i++) {
        /* Simulate work */
        volatile int dummy = 0;
        for (int j = 0; j < 10000; j++) {
            dummy += j;
        }

        /* Re-check checksum */
        jlong currentChecksum = calculate_checksum(ptr, length);
        if (currentChecksum != initialChecksum) {
            fprintf(stderr, "CORRUPTION DETECTED: checksum changed from %lld to %lld at iteration %d\n",
                    (long long)initialChecksum, (long long)currentChecksum, i);
            corrupted = JNI_TRUE;
            break;
        }
    }

    /* Release */
    (*env)->ReleasePrimitiveArrayCritical(env, array, ptr, JNI_ABORT);

    return corrupted;
}
