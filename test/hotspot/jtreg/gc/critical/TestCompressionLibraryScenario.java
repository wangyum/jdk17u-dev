/*
 * Copyright (c) 2024, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 */

/**
 * @test TestCompressionLibraryScenario
 * @summary Simulates real compression library behavior (zstd, snappy, gzip) to detect data corruption
 * @bug 8888888
 * @requires vm.gc.Shenandoah | vm.gc.ZGC | vm.gc.G1
 * @library /test/lib
 * @build TestCompressionLibraryScenario
 * @run main/othervm/native -Xmx256m -Xms256m -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=adaptive TestCompressionLibraryScenario
 */

import java.util.Random;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.concurrent.atomic.AtomicInteger;

public class TestCompressionLibraryScenario {

    static {
        System.loadLibrary("TestCompressionLibraryScenario");
    }

    // Simulates what compression libraries do:
    // 1. GetPrimitiveArrayCritical on input buffer
    // 2. GetPrimitiveArrayCritical on output buffer
    // 3. Process data (compress/decompress)
    // 4. ReleasePrimitiveArrayCritical on both
    private static native int simulateCompress(byte[] input, int inputLen,
                                                byte[] output, int outputLen);

    private static native int simulateDecompress(byte[] input, int inputLen,
                                                  byte[] output, int outputLen);

    // More realistic: multiple calls with state
    private static native long createCompressionContext();
    private static native void destroyCompressionContext(long ctx);
    private static native int compressChunk(long ctx, byte[] input, int inputLen,
                                            byte[] output, int outputLen, boolean isLast);

    private static final int CHUNK_SIZE = 64 * 1024; // 64KB chunks like Parquet
    private static final int NUM_ITERATIONS = 1000;
    private static final AtomicInteger corruptionCount = new AtomicInteger(0);

    public static void main(String[] args) throws Exception {
        System.out.println("=== Compression Library Scenario Test ===");
        System.out.println("This simulates real-world usage patterns like:");
        System.out.println("  - Apache Parquet");
        System.out.println("  - Snappy/Zstd/Gzip compression");
        System.out.println("  - RocksDB");
        System.out.println();

        // Test 1: Simple compress-decompress cycle
        System.out.println("Test 1: Simple compress-decompress cycle");
        testSimpleCompressDecompress();

        // Test 2: Streaming compression (like Parquet)
        System.out.println("\nTest 2: Streaming compression");
        testStreamingCompression();

        // Test 3: Concurrent compress operations
        System.out.println("\nTest 3: Concurrent compression");
        testConcurrentCompression();

        // Test 4: Java's built-in Deflater/Inflater (uses GetPrimitiveArrayCritical internally)
        System.out.println("\nTest 4: Java Deflater/Inflater");
        testJavaDeflater();

        System.out.println("\n=== Test Results ===");
        System.out.println("Total corruptions: " + corruptionCount.get());

        if (corruptionCount.get() > 0) {
            throw new RuntimeException("Data corruption detected in compression scenario!");
        }

        System.out.println("Test completed successfully");
    }

    private static void testSimpleCompressDecompress() throws Exception {
        Random rand = new Random(12345);

        for (int i = 0; i < NUM_ITERATIONS; i++) {
            // Create compressible data
            byte[] original = new byte[CHUNK_SIZE];

            // Mix of compressible and random data
            for (int j = 0; j < original.length; j++) {
                if (j % 10 == 0) {
                    original[j] = (byte) rand.nextInt(256);
                } else {
                    original[j] = 0;
                }
            }

            // Calculate CRC before compression
            CRC32 crc32 = new CRC32();
            crc32.update(original);
            long expectedCRC = crc32.getValue();

            // Compress
            byte[] compressed = new byte[CHUNK_SIZE * 2];
            int compressedLen = simulateCompress(original, original.length,
                                                compressed, compressed.length);

            if (compressedLen < 0) {
                System.err.println("Compression failed at iteration " + i);
                corruptionCount.incrementAndGet();
                continue;
            }

            // Decompress
            byte[] decompressed = new byte[CHUNK_SIZE];
            int decompressedLen = simulateDecompress(compressed, compressedLen,
                                                     decompressed, decompressed.length);

            if (decompressedLen != original.length) {
                System.err.println("Length mismatch at iteration " + i +
                                 ": expected " + original.length +
                                 ", got " + decompressedLen);
                corruptionCount.incrementAndGet();
                continue;
            }

            // Verify CRC
            crc32.reset();
            crc32.update(decompressed, 0, decompressedLen);
            long actualCRC = crc32.getValue();

            if (expectedCRC != actualCRC) {
                System.err.println("CRC mismatch at iteration " + i +
                                 ": expected " + expectedCRC +
                                 ", got " + actualCRC);
                corruptionCount.incrementAndGet();
            }

            // Trigger GC periodically
            if (i % 50 == 0) {
                System.gc();
                System.out.print(".");
            }
        }

        System.out.println();
    }

    private static void testStreamingCompression() throws Exception {
        // Simulates Parquet-like streaming compression
        Random rand = new Random(54321);

        for (int i = 0; i < 200; i++) {
            long ctx = createCompressionContext();

            if (ctx == 0) {
                System.err.println("Failed to create compression context");
                corruptionCount.incrementAndGet();
                continue;
            }

            try {
                byte[] allCompressed = new byte[CHUNK_SIZE * 5 * 2];
                int totalCompressed = 0;
                byte[] allOriginal = new byte[CHUNK_SIZE * 5];
                int totalOriginal = 0;

                // Compress multiple chunks
                for (int chunk = 0; chunk < 5; chunk++) {
                    byte[] chunkData = new byte[CHUNK_SIZE];
                    rand.nextBytes(chunkData);

                    System.arraycopy(chunkData, 0, allOriginal, totalOriginal, chunkData.length);
                    totalOriginal += chunkData.length;

                    boolean isLast = (chunk == 4);
                    int compressedLen = compressChunk(ctx, chunkData, chunkData.length,
                                                     allCompressed, allCompressed.length - totalCompressed,
                                                     isLast);

                    if (compressedLen < 0) {
                        System.err.println("Chunk compression failed");
                        corruptionCount.incrementAndGet();
                        break;
                    }

                    totalCompressed += compressedLen;
                }

                // Decompress all at once
                byte[] decompressed = new byte[totalOriginal];
                int decompressedLen = simulateDecompress(allCompressed, totalCompressed,
                                                        decompressed, decompressed.length);

                // Verify
                if (decompressedLen != totalOriginal) {
                    System.err.println("Streaming: length mismatch");
                    corruptionCount.incrementAndGet();
                } else {
                    boolean match = true;
                    for (int j = 0; j < totalOriginal; j++) {
                        if (allOriginal[j] != decompressed[j]) {
                            match = false;
                            break;
                        }
                    }

                    if (!match) {
                        System.err.println("Streaming: data mismatch at iteration " + i);
                        corruptionCount.incrementAndGet();
                    }
                }

            } finally {
                destroyCompressionContext(ctx);
            }

            if (i % 20 == 0) {
                System.gc();
                System.out.print(".");
            }
        }

        System.out.println();
    }

    private static void testConcurrentCompression() throws Exception {
        int numThreads = 4;
        Thread[] threads = new Thread[numThreads];

        for (int t = 0; t < numThreads; t++) {
            final int threadId = t;
            threads[t] = new Thread(() -> {
                Random rand = new Random(threadId);

                for (int i = 0; i < 200; i++) {
                    byte[] data = new byte[CHUNK_SIZE];
                    rand.nextBytes(data);

                    byte[] compressed = new byte[CHUNK_SIZE * 2];
                    byte[] decompressed = new byte[CHUNK_SIZE];

                    int compLen = simulateCompress(data, data.length,
                                                   compressed, compressed.length);
                    int decompLen = simulateDecompress(compressed, compLen,
                                                       decompressed, decompressed.length);

                    if (decompLen != data.length) {
                        System.err.println("Thread " + threadId + " length mismatch");
                        corruptionCount.incrementAndGet();
                        continue;
                    }

                    for (int j = 0; j < data.length; j++) {
                        if (data[j] != decompressed[j]) {
                            System.err.println("Thread " + threadId +
                                             " data mismatch at byte " + j);
                            corruptionCount.incrementAndGet();
                            break;
                        }
                    }
                }
            });
            threads[t].start();
        }

        // GC trigger thread
        Thread gcThread = new Thread(() -> {
            try {
                for (int i = 0; i < 500; i++) {
                    byte[] garbage = new byte[128 * 1024];
                    System.gc();
                    Thread.sleep(10);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        gcThread.setDaemon(true);
        gcThread.start();

        for (Thread t : threads) {
            t.join();
        }

        System.out.println("Concurrent test completed");
    }

    private static void testJavaDeflater() throws Exception {
        // Java's Deflater/Inflater use GetPrimitiveArrayCritical internally
        Random rand = new Random(99999);

        for (int i = 0; i < NUM_ITERATIONS; i++) {
            byte[] original = new byte[CHUNK_SIZE];
            rand.nextBytes(original);

            // Compress
            Deflater deflater = new Deflater();
            deflater.setInput(original);
            deflater.finish();

            byte[] compressed = new byte[CHUNK_SIZE * 2];
            int compressedLen = deflater.deflate(compressed);
            deflater.end();

            // Decompress
            Inflater inflater = new Inflater();
            inflater.setInput(compressed, 0, compressedLen);

            byte[] decompressed = new byte[CHUNK_SIZE];
            int decompressedLen = 0;

            try {
                decompressedLen = inflater.inflate(decompressed);
            } catch (Exception e) {
                System.err.println("Inflate failed at iteration " + i + ": " + e.getMessage());
                corruptionCount.incrementAndGet();
                continue;
            } finally {
                inflater.end();
            }

            // Verify
            if (decompressedLen != original.length) {
                System.err.println("Java Deflater: length mismatch at iteration " + i);
                corruptionCount.incrementAndGet();
                continue;
            }

            for (int j = 0; j < original.length; j++) {
                if (original[j] != decompressed[j]) {
                    System.err.println("Java Deflater: data mismatch at iteration " + i +
                                     ", byte " + j);
                    corruptionCount.incrementAndGet();
                    break;
                }
            }

            if (i % 100 == 0) {
                System.gc();
                System.out.print(".");
            }
        }

        System.out.println();
    }
}
