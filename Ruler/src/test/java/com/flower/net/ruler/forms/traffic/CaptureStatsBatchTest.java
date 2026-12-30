package com.flower.net.ruler.forms.traffic;

import com.flower.net.config.access.Access;
import com.flower.net.config.access.Protocol;
import com.flower.net.conntrack.TrafficDirection;
import com.flower.net.ruler.forms.traffic.CaptureStatsForm.EntryKey;
import javafx.beans.Observable;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaptureStatsBatchTest {
    static CapturedRequest request(String host, int port, long timestamp, Access access, boolean ruleMatched,
                                   TrafficDirection direction, int fromPort) {
        return new CapturedRequest(host, port, access, ruleMatched, Protocol.TCP, false, false, "192.168.1.10",
                fromPort, direction, timestamp);
    }

    /** The one-at-a-time algorithm CaptureStatsForm used before batching */
    static final class Sequential {
        final List<CaptureStatsEntry> entries = new ArrayList<>();
        final Map<EntryKey, CaptureStatsEntry> entriesByKey = new HashMap<>();

        void add(CapturedRequest request, int max) {
            EntryKey key = new EntryKey(request.getHost(), request.getPort());
            CaptureStatsEntry entry = entriesByKey.get(key);
            if (entry == null) {
                entry = new CaptureStatsEntry(key.host(), key.port());
                entry.record(request);
                entriesByKey.put(key, entry);
                entries.add(entry);
                while (entries.size() > max) {
                    CaptureStatsEntry oldest = entries.stream()
                            .min(Comparator.comparingLong(CaptureStatsEntry::getLastAccess))
                            .orElseThrow();
                    entries.remove(oldest);
                    entriesByKey.remove(new EntryKey(oldest.getHost(), oldest.getPort()));
                }
            } else {
                entry.record(request);
            }
        }
    }

    static String describe(CaptureStatsEntry entry) {
        return entry.getHost() + ":" + entry.getPort() + " count=" + entry.getCount() + " last=" + entry.getLastAccess()
                + " result=" + entry.getFilterResult() + " access=" + entry.getAccess() + " matched=" + entry.isRuleMatched()
                + " from=" + entry.getFrom() + " dirs=" + entry.getDirections() + " lastDir=" + entry.getLastDirection();
    }

    static List<String> describe(List<CaptureStatsEntry> entries) {
        return entries.stream().map(CaptureStatsBatchTest::describe).toList();
    }

    static void assertIndexMatches(List<CaptureStatsEntry> entries, Map<EntryKey, CaptureStatsEntry> entriesByKey) {
        assertEquals(entries.size(), entriesByKey.size());
        for (CaptureStatsEntry entry : entries) {
            assertTrue(entriesByKey.get(new EntryKey(entry.getHost(), entry.getPort())) == entry);
        }
    }

    @Test
    void matchesOneAtATimeOnRandomTraffic() {
        Random random = new Random(42);
        TrafficDirection[] directions = TrafficDirection.values();
        for (int round = 0; round < 300; round++) {
            int keys = 1 + random.nextInt(40);
            int max = random.nextInt(30);
            Sequential sequential = new Sequential();
            List<CaptureStatsEntry> entries = new ArrayList<>();
            Map<EntryKey, CaptureStatsEntry> entriesByKey = new HashMap<>();

            long now = 1_000;
            List<CapturedRequest> batch = new ArrayList<>();
            int requests = 1 + random.nextInt(400);
            for (int i = 0; i < requests; i++) {
                // Ties (same millisecond) and out-of-order timestamps, as from several connection threads
                now += random.nextInt(3);
                long timestamp = now - random.nextInt(4);
                // Skewed towards a few hot destinations
                int key = random.nextBoolean() ? random.nextInt(Math.min(keys, 4)) : random.nextInt(keys);
                CapturedRequest request = request("h" + key, 400 + key % 3, timestamp,
                        random.nextBoolean() ? Access.ALLOW : Access.DENY, random.nextBoolean(),
                        directions[random.nextInt(directions.length)], 1000 + i);
                // The limit field can change between batches, including to below the current count
                if (random.nextInt(50) == 0) {
                    CaptureStatsBatch.apply(batch, entries, entriesByKey, max);
                    batch.clear();
                    max = random.nextInt(30);
                }
                sequential.add(request, max);
                batch.add(request);
                if (random.nextInt(25) == 0) {
                    CaptureStatsBatch.apply(batch, entries, entriesByKey, max);
                    batch.clear();
                }
            }
            CaptureStatsBatch.apply(batch, entries, entriesByKey, max);

            assertEquals(describe(sequential.entries), describe(entries), "round " + round);
            assertIndexMatches(entries, entriesByKey);
        }
    }

    @Test
    void droppedDestinationStartsCountingAgainWithinOneBatch() {
        List<CaptureStatsEntry> entries = new ArrayList<>();
        Map<EntryKey, CaptureStatsEntry> entriesByKey = new HashMap<>();
        CaptureStatsBatch.apply(List.of(
                request("a", 1, 10, Access.ALLOW, false, TrafficDirection.OUT, 1),
                request("a", 1, 11, Access.ALLOW, false, TrafficDirection.OUT, 1),
                request("b", 1, 12, Access.ALLOW, false, TrafficDirection.OUT, 1),
                request("c", 1, 13, Access.ALLOW, false, TrafficDirection.OUT, 1), // drops a
                request("a", 1, 14, Access.DENY, false, TrafficDirection.IN, 2)),   // drops b, a starts again
                entries, entriesByKey, 2);

        assertEquals(List.of("c:1", "a:1"), entries.stream().map(e -> e.getHost() + ":" + e.getPort()).toList());
        assertEquals(1, entries.get(1).getCount());
        assertEquals("IN", entries.get(1).getDirections());
        assertEquals(Access.DENY, entries.get(1).getAccess());
        assertIndexMatches(entries, entriesByKey);
    }

    @Test
    void sortedTableSeesOneChangePerEntryPerBatch() {
        // With the extractor the form used before, to count the updates a sorted view would have re-sorted on
        ObservableList<CaptureStatsEntry> entries = FXCollections.observableArrayList(
                entry -> new Observable[] { entry.countProperty(), entry.lastAccessProperty() });
        Map<EntryKey, CaptureStatsEntry> entriesByKey = new HashMap<>();
        List<CapturedRequest> warmUp = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            warmUp.add(request("h" + i, 443, 1, Access.ALLOW, false, TrafficDirection.OUT, 1));
        }
        // Only new entries: a sorted view places them itself
        assertFalse(CaptureStatsBatch.apply(warmUp, entries, entriesByKey, 50));

        AtomicInteger updates = new AtomicInteger();
        AtomicInteger structural = new AtomicInteger();
        entries.addListener((ListChangeListener<CaptureStatsEntry>) change -> {
            while (change.next()) {
                if (change.wasUpdated()) {
                    updates.incrementAndGet();
                } else {
                    structural.incrementAndGet();
                }
            }
        });

        List<CapturedRequest> batch = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            batch.add(request("h" + i % 10, 443, 2 + i, Access.ALLOW, false, TrafficDirection.OUT, 1));
        }
        assertTrue(CaptureStatsBatch.apply(batch, entries, entriesByKey, 50));

        assertEquals(0, structural.get());
        // Count and last access per entry, instead of two per request
        assertTrue(updates.get() <= 20, "updates: " + updates.get());
        assertEquals(10_000 + 10, entries.stream().mapToLong(CaptureStatsEntry::getCount).sum());
    }
}
