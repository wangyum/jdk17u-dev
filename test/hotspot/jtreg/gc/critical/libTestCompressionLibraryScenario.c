/*
 * Copyright (c) 2024, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 */

#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

/*
 * Simple RLE compression (Run-Length Encoding)
 * This is simplified but demonstrates the pattern real compression libs use
 */
static int simple_compress(jbyte* input, int inputLen, jbyte* output, int outputLen) {
    int outPos = 0;
    int i = 0;

    while (i < inputLen && outPos < outputLen - 2) {
        jbyte current = input[i];
        int count = 1;

        // Count consecutive bytes
        while (i + count < inputLen && input[i + count] == current && count < 255) {
            count++;
        }

        // Write: [byte][count]
        output[outPos++] = current;
        output[outPos++] = (jbyte)count;

        i += count;
    }

    return outPos;
}

static int simple_decompress(jbyte* input, int inputLen, jbyte* output, int outputLen) {
    int outPos = 0;
    int i = 0;

    while (i < inputLen - 1 && outPos < outputLen) {
        jbyte value = input[i++];
        int count = input[i++] & 0xFF;

        for (int j = 0; j < count && outPos < outputLen; j++) {
            output[outPos++] = value;
        }
    }

    return outPos;
}

/*
 * Simulate what compression libraries do:
 * 1. Get critical pointer to input
 * 2. Get critical pointer to output
 * 3. Process (THIS IS WHERE BUG CAN MANIFEST - if object moved, pointers are wrong)
 * 4. Release both
 */
JNIEXPORT jint JNICALL
Java_TestCompressionLibraryScenario_simulateCompress(JNIEnv *env, jclass cls,
                                                      jbyteArray input, jint inputLen,
                                                      jbyteArray output, jint outputLen) {
    jbyte *inputPtr = NULL;
    jbyte *outputPtr = NULL;
    jint result = -1;

    /* Get input buffer - CRITICAL SECTION START */
    inputPtr = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
    if (inputPtr == NULL) {
        return -1;
    }

    /* Get output buffer - BOTH IN CRITICAL SECTION NOW */
    outputPtr = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
    if (outputPtr == NULL) {
        (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);
        return -1;
    }

    /*
     * BUG MANIFESTATION POINT:
     * If the object moved between resolve and pin, inputPtr/outputPtr
     * may point to old memory locations containing garbage or data from
     * other objects, leading to:
     * 1. Reading corrupted input data
     * 2. Writing to wrong memory location (could corrupt other objects!)
     */

    /* Perform compression */
    result = simple_compress(inputPtr, inputLen, outputPtr, outputLen);

    /* Release critical sections */
    (*env)->ReleasePrimitiveArrayCritical(env, output, outputPtr, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);

    return result;
}

JNIEXPORT jint JNICALL
Java_TestCompressionLibraryScenario_simulateDecompress(JNIEnv *env, jclass cls,
                                                        jbyteArray input, jint inputLen,
                                                        jbyteArray output, jint outputLen) {
    jbyte *inputPtr = NULL;
    jbyte *outputPtr = NULL;
    jint result = -1;

    inputPtr = (*env)->GetPrimitiveArrayCritical(env, input, NULL);
    if (inputPtr == NULL) {
        return -1;
    }

    outputPtr = (*env)->GetPrimitiveArrayCritical(env, output, NULL);
    if (outputPtr == NULL) {
        (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);
        return -1;
    }

    /* Decompress */
    result = simple_decompress(inputPtr, inputLen, outputPtr, outputLen);

    (*env)->ReleasePrimitiveArrayCritical(env, output, outputPtr, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);

    return result;
}

/*
 * Compression context for streaming operations
 */
typedef struct {
    jbyte* buffer;
    int bufferSize;
    int bufferPos;
} CompressionContext;

JNIEXPORT jlong JNICALL
Java_TestCompressionLibraryScenario_createCompressionContext(JNIEnv *env, jclass cls) {
    CompressionContext* ctx = (CompressionContext*)malloc(sizeof(CompressionContext));
    if (ctx == NULL) {
        return 0;
    }

    ctx->bufferSize = 1024 * 1024; // 1MB buffer
    ctx->buffer = (jbyte*)malloc(ctx->bufferSize);
    if (ctx->buffer == NULL) {
        free(ctx);
        return 0;
    }

    ctx->bufferPos = 0;
    return (jlong)(uintptr_t)ctx;
}

JNIEXPORT void JNICALL
Java_TestCompressionLibraryScenario_destroyCompressionContext(JNIEnv *env, jclass cls, jlong ctxPtr) {
    CompressionContext* ctx = (CompressionContext*)(uintptr_t)ctxPtr;
    if (ctx != NULL) {
        if (ctx->buffer != NULL) {
            free(ctx->buffer);
        }
        free(ctx);
    }
}

JNIEXPORT jint JNICALL
Java_TestCompressionLibraryScenario_compressChunk(JNIEnv *env, jclass cls,
                                                   jlong ctxPtr,
                                                   jbyteArray input, jint inputLen,
                                                   jbyteArray output, jint outputLen,
                                                   jboolean isLast) {
    CompressionContext* ctx = (CompressionContext*)(uintptr_t)ctxPtr;
    if (ctx == NULL) {
        return -1;
    }

    jbyte *inputPtr = NULL;
    jbyte *outputPtr = NULL;
    jint result = -1;

    /* Get critical pointers */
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
     * Streaming compression: accumulate in context buffer
     * This simulates what real streaming compressors do
     */

    /* Copy input to context buffer */
    if (ctx->bufferPos + inputLen <= ctx->bufferSize) {
        memcpy(ctx->buffer + ctx->bufferPos, inputPtr, inputLen);
        ctx->bufferPos += inputLen;
    }

    /* If this is the last chunk, compress everything */
    if (isLast) {
        result = simple_compress(ctx->buffer, ctx->bufferPos, outputPtr, outputLen);
        ctx->bufferPos = 0; // Reset for next use
    } else {
        result = 0; // Nothing output yet
    }

    (*env)->ReleasePrimitiveArrayCritical(env, output, outputPtr, 0);
    (*env)->ReleasePrimitiveArrayCritical(env, input, inputPtr, JNI_ABORT);

    return result;
}

/*
 * Additional test: Memory corruption detector
 * Write a pattern, get critical, check if pattern is still there
 */
JNIEXPORT jboolean JNICALL
Java_TestCompressionLibraryScenario_detectMemoryCorruption(JNIEnv *env, jclass cls,
                                                            jbyteArray array) {
    jint length = (*env)->GetArrayLength(env, array);
    jbyte *ptr = NULL;

    /* First pass: write pattern */
    ptr = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
    if (ptr == NULL) {
        return JNI_FALSE;
    }

    /* Write known pattern */
    for (jint i = 0; i < length; i++) {
        ptr[i] = (jbyte)(i & 0xFF);
    }

    (*env)->ReleasePrimitiveArrayCritical(env, array, ptr, 0);

    /* Force some delay to allow GC */
    volatile long dummy = 0;
    for (int i = 0; i < 100000; i++) {
        dummy += i;
    }

    /* Second pass: verify pattern */
    ptr = (*env)->GetPrimitiveArrayCritical(env, array, NULL);
    if (ptr == NULL) {
        return JNI_FALSE;
    }

    jboolean corrupted = JNI_FALSE;
    for (jint i = 0; i < length; i++) {
        if (ptr[i] != (jbyte)(i & 0xFF)) {
            fprintf(stderr, "MEMORY CORRUPTION at offset %d: expected %d, got %d\n",
                    i, i & 0xFF, ptr[i]);
            corrupted = JNI_TRUE;
            break;
        }
    }

    (*env)->ReleasePrimitiveArrayCritical(env, array, ptr, JNI_ABORT);

    return corrupted;
}
