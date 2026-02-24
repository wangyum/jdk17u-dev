/*
 * Copyright (c) 2024, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 */

/**
 * @test TestSafepointInCriticalWindow
 * @summary Aggressive test to trigger safepoint in the window between resolve and pin
 * @bug 8888888
 * @requires vm.gc.Shenandoah | vm.gc.ZGC
 * @library /test/lib
 * @build TestSafepointInCriticalWindow
 * @run main/othervm/native -Xmx256m -Xms256m -XX:+UseShenandoahGC -XX:ShenandoahGCHeuristics=aggressive -XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=1 TestSafepointInCriticalWindow
 * @run main/othervm/native -Xmx256m -Xms256m -XX:+UseZGC -XX:ZCollectionInterval=0.001 -XX:+UnlockDiagnosticVMOptions -XX:GuaranteedSafepointInterval=1 TestSafepointInCriticalWindow
 */

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;

public class TestSafepointInCriticalWindow {

    static {
        System.loadLibrary("TestSafepointInCriticalWindow");
    }

    // Native method that exposes the critical window
    private static native long accessArrayCriticalWithAddressCheck(byte[] array);

    // Native method that repeatedly accesses array and detects address changes
    private static native int detectAddressChanges(byte[] array, int iterations);

    // Native method with instrumentation to detect the exact moment of potential corruption
    private static native boolean testResolveAndPinWindow(byte[] array);

    private static final int NUM_THREADS = 8;
    private static final int ITERATIONS_PER_THREAD = 10000;
    private static final int ARRAY_SIZE = 64 * 1024; // 64KB
    private static final AtomicInteger totalCorruptions = new AtomicInteger(0);
    private static final AtomicInteger totalAddressChanges = new AtomicInteger(0);
    private static final AtomicLong totalIterations = new AtomicLong(0);

    public static void main(String[] args) throws Exception {
        System.out.println("Testing safepoint in critical window");
        System.out.println("GC: " + System.getProperty("java.vm.info"));
        System.out.println("This test uses GuaranteedSafepointInterval to force frequent safepoints");

        // Test 1: Concurrent access with forced safepoints
        System.out.println("\n=== Test 1: Concurrent Access with Forced Safepoints ===");
        testConcurrentAccess();

        // Test 2: Address change detection
        System.out.println("\n=== Test 2: Address Change Detection ===");
        testAddressChanges();

        // Test 3: Direct window testing
        System.out.println("\n=== Test 3: Direct Resolve-Pin Window Testing ===");
        testResolvePinWindow();

        // Results
        System.out.println("\n=== Results ===");
        System.out.println("Total iterations: " + totalIterations.get());
        System.out.println("Total corruptions detected: " + totalCorruptions.get());
        System.out.println("Total address changes detected: " + totalAddressChanges.get());

        if (totalCorruptions.get() > 0) {
            System.err.println("\n*** BUG DETECTED: Data corruption occurred! ***");
            System.err.println("This indicates that GetPrimitiveArrayCritical is not properly");
            System.err.println("protecting arrays from GC during the critical section.");
            throw new RuntimeException("Data corruption detected!");
        }

        if (totalAddressChanges.get() > 0) {
            System.err.println("\n*** POTENTIAL BUG: Object addresses changed! ***");
            System.err.println("Detected " + totalAddressChanges.get() + " address changes.");
            System.err.println("This suggests objects are moving during critical sections.");
            // Don't fail on address changes alone as some GCs may copy on release
        }

        System.out.println("\nTest completed - see results above");
    }

    private static void testConcurrentAccess() throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(NUM_THREADS + 1);
        Thread[] threads = new Thread[NUM_THREADS];

        // Create worker threads
        for (int t = 0; t < NUM_THREADS; t++) {
            final int threadId = t;
            threads[t] = new Thread(() -> {
                try {
                    byte[] array = new byte[ARRAY_SIZE];
                    // Fill with thread-specific pattern
                    for (int i = 0; i < array.length; i++) {
                        array[i] = (byte) (threadId + i);
                    }

                    // Wait for all threads
                    barrier.await();

                    // Perform iterations
                    for (int i = 0; i < ITERATIONS_PER_THREAD; i++) {
                        long result = accessArrayCriticalWithAddressCheck(array);

                        // Check for corruption marker (-1)
                        if (result == -1) {
                            System.err.println("Thread " + threadId + " detected corruption at iteration " + i);
                            totalCorruptions.incrementAndGet();
                        }

                        totalIterations.incrementAndGet();

                        // Periodic progress
                        if (i % 1000 == 0 && threadId == 0) {
                            System.out.print(".");
                        }
                    }

                } catch (Exception e) {
                    e.printStackTrace();
                }
            });
            threads[t].start();
        }

        // Wait for threads to be ready
        barrier.await();
        System.out.println("All threads started, running test...");

        // Start safepoint trigger thread
        Thread safepointThread = new Thread(() -> {
            try {
                for (int i = 0; i < 10000; i++) {
                    // Allocate to trigger GC and safepoints
                    byte[] garbage = new byte[128 * 1024];
                    Thread.yield(); // Encourage safepoint
                    Thread.sleep(1);
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        safepointThread.setDaemon(true);
        safepointThread.start();

        // Wait for all worker threads
        for (Thread t : threads) {
            t.join();
        }

        System.out.println("\nConcurrent access test completed");
    }

    private static void testAddressChanges() throws Exception {
        System.out.println("Detecting address changes during critical sections...");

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

        // Test address stability
        for (int i = 0; i < 100; i++) {
            byte[] array = new byte[ARRAY_SIZE];
            for (int j = 0; j < array.length; j++) {
                array[j] = (byte) (j & 0xFF);
            }

            // This native method will check if address changes during repeated access
            int changes = detectAddressChanges(array, 1000);

            if (changes > 0) {
                System.err.println("Iteration " + i + ": Detected " + changes + " address changes");
                totalAddressChanges.addAndGet(changes);
            }

            if (i % 10 == 0) {
                System.out.print(".");
            }
        }

        System.out.println("\nAddress change detection completed");
        gcThread.join();
    }

    private static void testResolvePinWindow() throws Exception {
        System.out.println("Testing the resolve-pin window directly...");

        // This test focuses on the exact window between:
        // JNIHandles::resolve_non_null(obj) and Universe::heap()->pin_object()

        Thread[] threads = new Thread[NUM_THREADS];
        final int iterations = 5000;

        for (int t = 0; t < NUM_THREADS; t++) {
            final int threadId = t;
            threads[t] = new Thread(() -> {
                byte[] array = new byte[ARRAY_SIZE];
                int windowHits = 0;

                for (int i = 0; i < iterations; i++) {
                    // Fill with known pattern
                    for (int j = 0; j < array.length; j++) {
                        array[j] = (byte) ((threadId * 256 + j) & 0xFF);
                    }

                    // Test the window - returns true if corruption detected
                    boolean corrupted = testResolveAndPinWindow(array);

                    if (corrupted) {
                        windowHits++;
                        totalCorruptions.incrementAndGet();
                        System.err.println("Thread " + threadId + " hit the window at iteration " + i);
                    }

                    // Allocate garbage to trigger GC
                    if (i % 100 == 0) {
                        byte[] garbage = new byte[64 * 1024];
                    }
                }

                if (windowHits > 0) {
                    System.err.println("Thread " + threadId + " total window hits: " + windowHits);
                }
            });
            threads[t].start();
        }

        // GC trigger
        Thread gcThread = new Thread(() -> {
            try {
                for (int i = 0; i < 5000; i++) {
                    System.gc();
                    Thread.sleep(2);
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

        System.out.println("Window testing completed");
    }
}
