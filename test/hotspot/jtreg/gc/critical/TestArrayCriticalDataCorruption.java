/*
 * Copyright (c) 2024, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 */

/**
 * @test TestArrayCriticalDataCorruption
 * @summary Test for data corruption when GetPrimitiveArrayCritical is used with concurrent GC
 * @bug 8888888
 * @requires vm.gc.Shenandoah | vm.gc.ZGC | vm.gc.G1
 * @library /test/lib
 * @build TestArrayCriticalDataCorruption
 * @run main/othervm/native -Xmx512m -Xms512m -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=aggressive TestArrayCriticalDataCorruption
 * @run main/othervm/native -Xmx512m -Xms512m -XX:+UseZGC -XX:ZCollectionInterval=0.001 TestArrayCriticalDataCorruption
 * @run main/othervm/native -Xmx512m -Xms512m -XX:+UseG1GC -XX:G1PeriodicGCInterval=100 TestArrayCriticalDataCorruption
 */

import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CyclicBarrier;
import java.util.Arrays;

public class TestArrayCriticalDataCorruption {

    static {
        System.loadLibrary("TestArrayCriticalDataCorruption");
    }

    // Native method that simulates compression library behavior
    // Returns checksum of processed data
    private static native long processArrayCritical(byte[] input, byte[] output, int length, boolean slowPath);

    // Native method that forces a delay in critical section
    private static native long processArrayCriticalWithDelay(byte[] input, byte[] output, int length, int delayMs);

    // Native method to verify if object moved during critical section
    private static native boolean detectObjectMovement(byte[] array);

    private static final int ARRAY_SIZE = 1024 * 1024; // 1MB
    private static final int ITERATIONS = 10000;
    private static final int GC_THREADS = 4;
    private static final AtomicInteger corruptionCount = new AtomicInteger(0);
    private static final AtomicInteger movementDetected = new AtomicInteger(0);
    private static final AtomicBoolean testFailed = new AtomicBoolean(false);

    public static void main(String[] args) throws Exception {
        System.out.println("Starting Array Critical Data Corruption Test");
        System.out.println("GC: " + System.getProperty("java.vm.info"));

        // Test 1: Basic corruption detection
        System.out.println("\n=== Test 1: Basic Corruption Detection ===");
        testBasicCorruption();

        // Test 2: Concurrent GC stress test
        System.out.println("\n=== Test 2: Concurrent GC Stress Test ===");
        testConcurrentGCStress();

        // Test 3: Object movement detection
        System.out.println("\n=== Test 3: Object Movement Detection ===");
        testObjectMovement();

        // Test 4: Compression-like workload
        System.out.println("\n=== Test 4: Compression-like Workload ===");
        testCompressionWorkload();

        // Report results
        System.out.println("\n=== Test Results ===");
        System.out.println("Total corruptions detected: " + corruptionCount.get());
        System.out.println("Object movements detected: " + movementDetected.get());

        if (testFailed.get()) {
            throw new RuntimeException("Test FAILED: Data corruption or object movement detected!");
        } else {
            System.out.println("Test PASSED: No corruption detected (but this doesn't mean the bug doesn't exist)");
        }
    }

    private static void testBasicCorruption() throws Exception {
        byte[] input = new byte[ARRAY_SIZE];
        byte[] output = new byte[ARRAY_SIZE];
        Random rand = new Random(12345);

        for (int i = 0; i < 100; i++) {
            // Fill with random data
            rand.nextBytes(input);

            // Calculate expected checksum
            long expectedChecksum = calculateChecksum(input);

            // Process through native (this uses GetPrimitiveArrayCritical)
            long nativeChecksum = processArrayCritical(input, output, input.length, false);

            // Verify
            if (expectedChecksum != nativeChecksum) {
                System.err.println("CORRUPTION at iteration " + i + ": expected=" + expectedChecksum + ", got=" + nativeChecksum);
                corruptionCount.incrementAndGet();
                testFailed.set(true);
            }

            // Trigger GC
            if (i % 10 == 0) {
                System.gc();
            }
        }

        System.out.println("Basic corruption test completed: " + corruptionCount.get() + " corruptions");
    }

    private static void testConcurrentGCStress() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(GC_THREADS + 1);
        Thread[] gcThreads = new Thread[GC_THREADS];

        // Start GC trigger threads
        for (int t = 0; t < GC_THREADS; t++) {
            gcThreads[t] = new Thread(() -> {
                try {
                    barrier.await();
                    for (int i = 0; i < 1000; i++) {
                        // Allocate garbage
                        byte[] garbage = new byte[512 * 1024];
                        Arrays.fill(garbage, (byte) 0xFF);

                        // Force GC
                        System.gc();

                        Thread.sleep(1);
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
            });
            gcThreads[t].setDaemon(true);
            gcThreads[t].start();
        }

        // Wait for all threads to be ready
        barrier.await();

        // Main workload: process arrays while GC is happening
        byte[] input = new byte[ARRAY_SIZE];
        byte[] output = new byte[ARRAY_SIZE];
        Random rand = new Random(54321);

        for (int i = 0; i < ITERATIONS; i++) {
            rand.nextBytes(input);
            long expectedChecksum = calculateChecksum(input);

            // Process with slow path to increase chance of GC during critical section
            long nativeChecksum = processArrayCritical(input, output, input.length, true);

            if (expectedChecksum != nativeChecksum) {
                System.err.println("CORRUPTION in concurrent test at iteration " + i);
                corruptionCount.incrementAndGet();
                testFailed.set(true);
            }

            if (i % 100 == 0) {
                System.out.print(".");
            }
        }

        System.out.println("\nConcurrent GC stress test completed: " + corruptionCount.get() + " corruptions");

        // Wait for GC threads
        for (Thread t : gcThreads) {
            t.join();
        }
    }

    private static void testObjectMovement() throws Exception {
        System.out.println("Testing object movement during critical section...");

        // Create threads that will trigger GC
        Thread gcThread = new Thread(() -> {
            try {
                for (int i = 0; i < 5000; i++) {
                    byte[] garbage = new byte[256 * 1024];
                    System.gc();
                    Thread.sleep(1);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        gcThread.setDaemon(true);
        gcThread.start();

        // Test object movement detection
        for (int i = 0; i < 1000; i++) {
            byte[] testArray = new byte[ARRAY_SIZE];
            Arrays.fill(testArray, (byte) 0xAA);

            boolean moved = detectObjectMovement(testArray);
            if (moved) {
                System.err.println("OBJECT MOVEMENT DETECTED at iteration " + i);
                movementDetected.incrementAndGet();
                testFailed.set(true);
            }

            if (i % 100 == 0) {
                System.out.print(".");
            }
        }

        System.out.println("\nObject movement test completed: " + movementDetected.get() + " movements detected");
        gcThread.join();
    }

    private static void testCompressionWorkload() throws Exception {
        // Simulate real compression library workload
        System.out.println("Simulating compression workload...");

        byte[] input = new byte[ARRAY_SIZE];
        byte[] output = new byte[ARRAY_SIZE];
        Random rand = new Random(99999);

        // Create compressible data (lots of zeros with some random bytes)
        for (int i = 0; i < input.length; i++) {
            if (i % 100 == 0) {
                input[i] = (byte) rand.nextInt(256);
            } else {
                input[i] = 0;
            }
        }

        // Start background GC
        Thread gcThread = new Thread(() -> {
            try {
                for (int i = 0; i < 2000; i++) {
                    byte[] garbage = new byte[512 * 1024];
                    System.gc();
                    Thread.sleep(2);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        gcThread.setDaemon(true);
        gcThread.start();

        // Process data with varying delays (simulating compression work)
        for (int i = 0; i < 500; i++) {
            long expectedChecksum = calculateChecksum(input);

            // Use varying delays to increase chance of hitting the window
            int delay = (i % 10) + 1;
            long nativeChecksum = processArrayCriticalWithDelay(input, output, input.length, delay);

            if (expectedChecksum != nativeChecksum) {
                System.err.println("CORRUPTION in compression workload at iteration " + i +
                                 " with delay " + delay + "ms");
                corruptionCount.incrementAndGet();
                testFailed.set(true);
            }

            if (i % 50 == 0) {
                System.out.print(".");
            }
        }

        System.out.println("\nCompression workload test completed");
        gcThread.join();
    }

    private static long calculateChecksum(byte[] data) {
        long checksum = 0;
        for (int i = 0; i < data.length; i++) {
            checksum = checksum * 31 + (data[i] & 0xFF);
        }
        return checksum;
    }
}
