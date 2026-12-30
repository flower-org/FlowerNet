package com.flower.net.packetui.bench;

import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.OperatingSystemMXBean;
import com.sun.management.ThreadMXBean;

import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;

/**
 * Watches this JVM while a scenario runs: heap use (sampled), allocation, GC pauses, and CPU time of the process and
 * of the threads that matter. Only this benchmark's own JVM; nothing outside it is touched.
 */
final class JvmMeter {
    static final long SAMPLE_NANOS = 50_000_000L;

    record Pause(String collector, String action, String cause, long startMillis, long millis) { }

    private final MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
    private final ThreadMXBean threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    private final OperatingSystemMXBean os = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private final List<Pause> pauses = new ArrayList<>();
    private final List<NotificationListener> listeners = new ArrayList<>();
    private volatile long peakHeapUsed;
    private volatile boolean sampling = true;
    private final Thread sampler;

    JvmMeter() {
        threads.setThreadAllocatedMemoryEnabled(true);
        threads.setThreadCpuTimeEnabled(true);
        for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            NotificationListener listener = (notification, handback) -> {
                if (GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(notification.getType())) {
                    GarbageCollectionNotificationInfo info =
                            GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData());
                    // G1's concurrent cycle runs alongside the application; only the stop-the-world pauses count.
                    // The benchmark's own System.gc() calls (to measure retained heap) aren't the application's.
                    if (!info.getGcName().contains("Concurrent") && !"System.gc()".equals(info.getGcCause())) {
                        synchronized (pauses) {
                            pauses.add(new Pause(info.getGcName(), info.getGcAction(), info.getGcCause(),
                                    info.getGcInfo().getStartTime(), info.getGcInfo().getDuration()));
                        }
                    }
                }
            };
            ((NotificationEmitter) collector).addNotificationListener(listener, null, null);
            listeners.add(listener);
        }
        sampler = new Thread(() -> {
            while (sampling) {
                peakHeapUsed = Math.max(peakHeapUsed, memory.getHeapMemoryUsage().getUsed());
                LockSupport.parkNanos(SAMPLE_NANOS);
            }
        }, "bench-heap-sampler");
        sampler.setDaemon(true);
        sampler.start();
    }

    long heapUsed() {
        return memory.getHeapMemoryUsage().getUsed();
    }

    long heapCommitted() {
        return memory.getHeapMemoryUsage().getCommitted();
    }

    /** Highest sampled heap use since the last reset. */
    long peakHeapUsed() {
        return Math.max(peakHeapUsed, heapUsed());
    }

    void resetPeak() {
        peakHeapUsed = heapUsed();
    }

    /** Heap still in use after a full collection: what the application holds on to. */
    long retainedHeap() {
        System.gc();
        System.gc();
        return heapUsed();
    }

    void stop() {
        sampling = false;
    }

    /** GC pauses so far. */
    List<Pause> pauses() {
        synchronized (pauses) {
            return List.copyOf(pauses);
        }
    }

    /** CPU time of the whole process, in nanos. */
    long processCpuNanos() {
        return os.getProcessCpuTime();
    }

    /** A point-in-time reading of every live thread's CPU time and allocation, keyed by thread name. */
    record ThreadSnapshot(Map<String, Long> cpuNanos, Map<String, Long> allocatedBytes, long totalAllocated) { }

    ThreadSnapshot threadSnapshot() {
        long[] ids = threads.getAllThreadIds();
        long[] allocated = threads.getThreadAllocatedBytes(ids);
        long[] cpu = threads.getThreadCpuTime(ids);
        java.lang.management.ThreadInfo[] infos = threads.getThreadInfo(ids);
        Map<String, Long> cpuByName = new HashMap<>();
        Map<String, Long> allocatedByName = new HashMap<>();
        long total = 0;
        for (int i = 0; i < ids.length; i++) {
            if (infos[i] == null) {
                continue;
            }
            String name = group(infos[i].getThreadName());
            if (cpu[i] >= 0) {
                cpuByName.merge(name, cpu[i], Long::sum);
            }
            if (allocated[i] >= 0) {
                allocatedByName.merge(name, allocated[i], Long::sum);
                total += allocated[i];
            }
        }
        return new ThreadSnapshot(cpuByName, allocatedByName, total);
    }

    /** Threads reported on their own; everything else is "other". */
    static String group(String threadName) {
        if (threadName.equals("JavaFX Application Thread")) {
            return "fx";
        }
        if (threadName.startsWith("decider-server-")) {
            return "decider";
        }
        if (threadName.startsWith("bench-")) {
            return "benchmark";
        }
        if (threadName.startsWith("QuantumRenderer") || threadName.startsWith("Prism")) {
            return "render";
        }
        return "other";
    }

    static long delta(Map<String, Long> after, Map<String, Long> before, String name) {
        return after.getOrDefault(name, 0L) - before.getOrDefault(name, 0L);
    }
}
