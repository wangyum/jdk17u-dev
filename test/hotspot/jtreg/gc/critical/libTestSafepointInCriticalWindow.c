/*
 * Copyright (c) 2024, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 */

#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#else
#include <unistd.h>
#endif

/*
 * This method captures the array address and verifies data integrity
 * Returns -1 if corruption detected, checksum otherwise
 */
JNIEXPORT jlong JNICALL
Java_TestSafepointInCriticalWindow_accessArrayCriticalWithAddressCheck(JNIEnv *env, jclass cls,
                                                                        jbyteArray array) {
    jbyte *ptr = NULL;
    jlong checksum = 0;

    /* Get the array length first (before critical section) */
    jint length = (*env)->GetArrayLength(env, array);

    /*
     * CRITICAL WINDOW: Between this GetPrimitiveArrayCritical and the actual
     * pinning, if a safepoint occurs and GC runs, the object could move!
     */
    ptr = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
    if (ptr == NULL) {
        return -1;
    }

    /*
     * At this point, we SHOULD have exclusive access to unmoved data
     * But if the bug exists, we might be reading from the old location
     * while the object has already moved!
     */

    /* Calculate checksum */
    for (jint i = 0; i < length; i++) {
        checksum = checksum * 31 + (ptr[i] & 0xFF);
    }

    /* Verify data integrity - check if bytes match expected pattern */
    /* The Java side fills with (threadId + i) pattern */
    jboolean dataOk = JNI_TRUE;
    for (jint i = 0; i < length && i < 1000; i++) {
        /* Just verify data is readable and consistent */
        volatile jbyte b = ptr[i];
        if (i > 0 && (ptr[i] - ptr[i-1] != 1) && (ptr[i] - ptr[i-1] != -255)) {
            /* Pattern broken - possible corruption */
            dataOk = JNI_FALSE;
            break;
        }
    }

    (*env)->ReleasePrimitiveArrayCritical(env, array, ptr, JNI_ABORT);

    return dataOk ? checksum : -1;
}

/*
 * This method repeatedly accesses the array and checks if the address changes
 * Returns the number of address changes detected
 */
JNIEXPORT jint JNICALL
Java_TestSafepointInCriticalWindow_detectAddressChanges(JNIEnv *env, jclass cls,
                                                         jbyteArray array,
                                                         jint iterations) {
    jint changes = 0;
    void* lastAddress = NULL;

    for (jint i = 0; i < iterations; i++) {
        jbyte *ptr = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
        if (ptr == NULL) {
            continue;
        }

        void* currentAddress = (void*)ptr;

        /* Check if address changed since last access */
        if (lastAddress != NULL && lastAddress != currentAddress) {
            changes++;
            fprintf(stderr, "Address changed: %p -> %p (iteration %d)\n",
                    lastAddress, currentAddress, i);
        }

        lastAddress = currentAddress;

        (*env)->ReleasePrimitiveArrayCritical(env, array, ptr, JNI_ABORT);

        /* Small delay to allow GC */
        volatile int dummy = 0;
        for (int j = 0; j < 100; j++) {
            dummy += j;
        }
    }

    return changes;
}

/*
 * This method attempts to detect corruption in the resolve-pin window
 *
 * Strategy:
 * 1. Read data before entering critical section
 * 2. Enter critical section
 * 3. Verify data matches what we read before
 * 4. Do some work to increase window
 * 5. Verify data again
 *
 * If the object moved between resolve and pin, we might read different data
 */
JNIEXPORT jboolean JNICALL
Java_TestSafepointInCriticalWindow_testResolveAndPinWindow(JNIEnv *env, jclass cls,
                                                            jbyteArray array) {
    jint length = (*env)->GetArrayLength(env, array);
    jboolean corrupted = JNI_FALSE;

    /* First, read some data outside critical section */
    jbyte expectedFirst, expectedLast;
    {
        jbyte *ptr = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
        if (ptr == NULL) {
            return JNI_FALSE;
        }
        expectedFirst = ptr[0];
        expectedLast = ptr[length - 1];
        (*env)->ReleasePrimitiveArrayCritical(env, array, ptr, JNI_ABORT);
    }

    /*
     * Now enter critical section again
     * If a GC happened between resolve and pin, we might get different data
     */
    {
        jbyte *ptr = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
        if (ptr == NULL) {
            return JNI_FALSE;
        }

        /* Check if data matches */
        if (ptr[0] != expectedFirst || ptr[length - 1] != expectedLast) {
            fprintf(stderr, "DATA CORRUPTION: first byte: expected=%d got=%d, "
                           "last byte: expected=%d got=%d\n",
                    expectedFirst, ptr[0], expectedLast, ptr[length - 1]);
            corrupted = JNI_TRUE;
        }

        /* Do some work to hold the critical section */
        volatile long dummy = 0;
        for (int i = 0; i < 10000; i++) {
            dummy += i;
        }

        /* Verify again */
        if (ptr[0] != expectedFirst || ptr[length - 1] != expectedLast) {
            fprintf(stderr, "DATA CORRUPTION (after delay): first byte: expected=%d got=%d, "
                           "last byte: expected=%d got=%d\n",
                    expectedFirst, ptr[0], expectedLast, ptr[length - 1]);
            corrupted = JNI_TRUE;
        }

        (*env)->ReleasePrimitiveArrayCritical(env, array, ptr, JNI_ABORT);
    }

    return corrupted;
}

/*
 * Advanced test: Try to detect the exact moment when object moves
 * by repeatedly checking memory content
 */
JNIEXPORT jboolean JNICALL
Java_TestSafepointInCriticalWindow_detectMovementDuringCritical(JNIEnv *env, jclass cls,
                                                                 jbyteArray array) {
    jbyte *ptr = NULL;
    jboolean moved = JNI_FALSE;
    jint length = (*env)->GetArrayLength(env, array);

    /* Enter critical section */
    ptr = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
    if (ptr == NULL) {
        return JNI_FALSE;
    }

    /* Save initial values */
    jbyte initialFirst = ptr[0];
    jbyte initialMid = ptr[length / 2];
    jbyte initialLast = ptr[length - 1];

    /*
     * Hold the critical section and periodically check if data changes
     * If object moves while we hold the pointer, data will change
     */
    for (int i = 0; i < 100; i++) {
        /* Do some work */
        volatile long dummy = 0;
        for (int j = 0; j < 1000; j++) {
            dummy += j;
        }

        /* Re-check data */
        if (ptr[0] != initialFirst ||
            ptr[length / 2] != initialMid ||
            ptr[length - 1] != initialLast) {
            fprintf(stderr, "MOVEMENT DETECTED: Data changed during critical section!\n");
            fprintf(stderr, "  First: %d -> %d\n", initialFirst, ptr[0]);
            fprintf(stderr, "  Mid:   %d -> %d\n", initialMid, ptr[length / 2]);
            fprintf(stderr, "  Last:  %d -> %d\n", initialLast, ptr[length - 1]);
            moved = JNI_TRUE;
            break;
        }
    }

    (*env)->ReleasePrimitiveArrayCritical(env, array, ptr, JNI_ABORT);

    return moved;
}
