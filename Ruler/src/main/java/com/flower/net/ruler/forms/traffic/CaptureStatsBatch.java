package com.flower.net.ruler.forms.traffic;

import com.flower.net.ruler.forms.traffic.CaptureStatsForm.EntryKey;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Applies a batch of captured requests to the Capture Stats entries with the same result as adding them one at a
 * time: each request counts towards its host:port entry, and when a new entry takes the count above the limit, the
 * least recently accessed entries are dropped (on equal access times, the earliest created). A dropped host:port that
 * comes back starts counting from 1.
 * <p>
 * The batch is played out on placeholder slots first; the list then gets at most one removal and one addition, and
 * each touched entry's properties change once, instead of a list change per request.
 * UI thread only.
 */
final class CaptureStatsBatch {
    private CaptureStatsBatch() {}

    /** An entry as the batch plays out: an existing entry, or one the batch creates */
    private static final class Slot {
        final EntryKey key;
        final @Nullable CaptureStatsEntry existing;
        /** Position in the entry list; entries the batch creates come after the existing ones, in creation order */
        final long order;
        long lastAccess;
        final List<CapturedRequest> requests = new ArrayList<>();

        Slot(EntryKey key, @Nullable CaptureStatsEntry existing, long order, long lastAccess) {
            this.key = key;
            this.existing = existing;
            this.order = order;
            this.lastAccess = lastAccess;
        }
    }

    /** Least recently accessed first; on ties, the earliest in the list, as a scan of the list for the minimum finds */
    private static final Comparator<Slot> EVICTION_ORDER =
            Comparator.<Slot>comparingLong(slot -> slot.lastAccess).thenComparingLong(slot -> slot.order);

    /**
     * @param requests requests that passed the capture filter, in arrival order
     * @param entries the entry list, in creation order
     * @param entriesByKey index of entries
     * @param maxEntries limit on the number of entries
     * @return whether existing entries changed in place: a sorted view must re-sort, since in-place changes don't
     * move entries by themselves (added and removed entries do update a sorted view)
     */
    static boolean apply(List<CapturedRequest> requests, List<CaptureStatsEntry> entries,
                      Map<EntryKey, CaptureStatsEntry> entriesByKey, int maxEntries) {
        if (requests.isEmpty()) {
            return false;
        }
        /* Live slots by key, for keys the batch touched (and for all entries once eviction has been needed) */
        Map<EntryKey, Slot> live = new HashMap<>();
        /* Live slots in eviction order; holds every live entry once eviction has been needed */
        TreeSet<Slot> byAge = new TreeSet<>(EVICTION_ORDER);
        boolean allIndexed = false;
        @Nullable IdentityHashMap<CaptureStatsEntry, Integer> positions = null;
        Set<EntryKey> droppedExisting = new HashSet<>();
        List<CaptureStatsEntry> dropped = new ArrayList<>();
        int liveCount = entries.size();
        long nextOrder = entries.size();

        for (CapturedRequest request : requests) {
            EntryKey key = new EntryKey(request.getHost(), request.getPort());
            Slot slot = live.get(key);
            if (slot == null) {
                CaptureStatsEntry existing = droppedExisting.contains(key) ? null : entriesByKey.get(key);
                if (existing != null) {
                    // Untouched so far; if all entries were indexed it would have a slot already
                    if (positions == null) {
                        positions = positionsOf(entries);
                    }
                    slot = new Slot(key, existing, checkNotNull(positions.get(existing)), existing.getLastAccess());
                    live.put(key, slot);
                    byAge.add(slot);
                    record(slot, request, byAge);
                } else {
                    slot = new Slot(key, null, nextOrder++, Long.MIN_VALUE);
                    live.put(key, slot);
                    byAge.add(slot);
                    liveCount++;
                    record(slot, request, byAge);
                    if (liveCount > maxEntries && !allIndexed) {
                        if (positions == null) {
                            positions = positionsOf(entries);
                        }
                        for (CaptureStatsEntry entry : entries) {
                            EntryKey entryKey = new EntryKey(entry.getHost(), entry.getPort());
                            if (!live.containsKey(entryKey) && !droppedExisting.contains(entryKey)) {
                                Slot entrySlot = new Slot(entryKey, entry, checkNotNull(positions.get(entry)), entry.getLastAccess());
                                live.put(entryKey, entrySlot);
                                byAge.add(entrySlot);
                            }
                        }
                        allIndexed = true;
                    }
                    while (liveCount > maxEntries) {
                        Slot oldest = byAge.pollFirst();
                        if (oldest == null) {
                            break;
                        }
                        live.remove(oldest.key);
                        liveCount--;
                        if (oldest.existing != null) {
                            droppedExisting.add(oldest.key);
                            dropped.add(oldest.existing);
                        }
                    }
                }
            } else {
                record(slot, request, byAge);
            }
        }

        if (!dropped.isEmpty()) {
            Set<CaptureStatsEntry> droppedSet = Collections.newSetFromMap(new IdentityHashMap<>());
            droppedSet.addAll(dropped);
            entries.removeAll(droppedSet);
            for (CaptureStatsEntry entry : dropped) {
                entriesByKey.remove(new EntryKey(entry.getHost(), entry.getPort()));
            }
        }

        boolean existingChanged = false;
        List<Slot> created = new ArrayList<>();
        for (Slot slot : live.values()) {
            if (slot.requests.isEmpty()) {
                continue;
            }
            if (slot.existing != null) {
                slot.existing.recordAll(slot.requests);
                existingChanged = true;
            } else {
                created.add(slot);
            }
        }
        if (!created.isEmpty()) {
            created.sort(Comparator.comparingLong(slot -> slot.order));
            List<CaptureStatsEntry> newEntries = new ArrayList<>(created.size());
            for (Slot slot : created) {
                CaptureStatsEntry entry = new CaptureStatsEntry(slot.key.host(), slot.key.port());
                entry.recordAll(slot.requests);
                entriesByKey.put(slot.key, entry);
                newEntries.add(entry);
            }
            entries.addAll(newEntries);
        }
        return existingChanged;
    }

    /** Keeps the slot's access time as CaptureStatsEntry.record would, and its place in the eviction order */
    private static void record(Slot slot, CapturedRequest request, TreeSet<Slot> byAge) {
        slot.requests.add(request);
        long timestamp = request.getCreationTimestamp();
        // An equal timestamp keeps the access time, so the slot keeps its place
        if (timestamp > slot.lastAccess) {
            byAge.remove(slot);
            slot.lastAccess = timestamp;
            byAge.add(slot);
        }
    }

    private static IdentityHashMap<CaptureStatsEntry, Integer> positionsOf(List<CaptureStatsEntry> entries) {
        IdentityHashMap<CaptureStatsEntry, Integer> positions = new IdentityHashMap<>(entries.size() * 2);
        for (int i = 0; i < entries.size(); i++) {
            positions.put(entries.get(i), i);
        }
        return positions;
    }
}
