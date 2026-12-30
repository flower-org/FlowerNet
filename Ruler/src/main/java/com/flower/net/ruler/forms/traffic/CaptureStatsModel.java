package com.flower.net.ruler.forms.traffic;

import com.flower.net.ruler.forms.traffic.CaptureStatsForm.EntryKey;
import javafx.collections.ObservableList;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The Capture Stats entries, and the list the table shows them from. Normally they're the same: each batch changes the
 * shown entries directly. While {@link #freeze() frozen}, the shown entries and their values stay exactly as they were.
 * Statistics keep counting on private copies, so nothing is queued and the copies never outnumber the entry limit.
 * {@link #resume()} writes the copies back into the shown entries, so surviving entries keep their identity, and
 * applies everything that happened in one removal and one addition.
 * <p>
 * UI thread only; doesn't need the JavaFX toolkit.
 */
final class CaptureStatsModel {
    /** What the table shows (through its sorted view), in creation order */
    final ObservableList<CaptureStatsEntry> shown;
    /** The entries statistics count on: {@link #shown} itself, or private copies while frozen */
    private List<CaptureStatsEntry> entries;
    /** Index of {@link #entries} */
    private final Map<EntryKey, CaptureStatsEntry> entriesByKey = new HashMap<>();
    /** While frozen: the shown entry each copy was made from. Null when live. */
    private @Nullable IdentityHashMap<CaptureStatsEntry, CaptureStatsEntry> originals;

    CaptureStatsModel(ObservableList<CaptureStatsEntry> shown) {
        this.shown = shown;
        this.entries = shown;
    }

    boolean isFrozen() {
        return originals != null;
    }

    /**
     * Counts requests that passed the capture filter, exactly as {@link CaptureStatsBatch} does.
     * @return whether the shown entries changed in place, so the sorted view must re-sort; never while frozen
     */
    boolean add(List<CapturedRequest> requests, int maxEntries) {
        boolean changedInPlace = CaptureStatsBatch.apply(requests, entries, entriesByKey, maxEntries);
        return changedInPlace && !isFrozen();
    }

    /** Stops changes from reaching the shown entries until {@link #resume()}. Does nothing if already frozen. */
    void freeze() {
        if (isFrozen()) {
            return;
        }
        IdentityHashMap<CaptureStatsEntry, CaptureStatsEntry> copiesOf = new IdentityHashMap<>(shown.size() * 2);
        List<CaptureStatsEntry> copies = new ArrayList<>(shown.size());
        for (CaptureStatsEntry entry : shown) {
            CaptureStatsEntry copy = entry.copy();
            copiesOf.put(copy, entry);
            copies.add(copy);
            entriesByKey.put(new EntryKey(entry.getHost(), entry.getPort()), copy);
        }
        entries = copies;
        originals = copiesOf;
    }

    /**
     * Brings the shown entries up to date and goes live again. Entries that survived keep their identity and take
     * their new values; dropped ones are removed in one change, and new ones are added in one change, in creation order.
     * Does nothing if not frozen.
     * @return whether anything changed, so the sorted view must re-sort
     */
    boolean resume() {
        IdentityHashMap<CaptureStatsEntry, CaptureStatsEntry> copiesOf = originals;
        if (copiesOf == null) {
            return false;
        }
        List<CaptureStatsEntry> current = new ArrayList<>(entries.size());
        List<CaptureStatsEntry> added = new ArrayList<>();
        Set<CaptureStatsEntry> kept = Collections.newSetFromMap(new IdentityHashMap<>(entries.size() * 2));
        boolean changed = false;
        for (CaptureStatsEntry entry : entries) {
            CaptureStatsEntry original = copiesOf.get(entry);
            if (original != null) {
                if (!sameValues(original, entry)) {
                    original.copyValuesFrom(entry);
                    changed = true;
                }
                kept.add(original);
                current.add(original);
            } else {
                added.add(entry);
                current.add(entry);
            }
        }
        // Survivors keep their order and new entries come after them, so this is the order the copies were in
        if (shown.size() != kept.size()) {
            Set<CaptureStatsEntry> dropped = Collections.newSetFromMap(new IdentityHashMap<>());
            for (CaptureStatsEntry entry : shown) {
                if (!kept.contains(entry)) {
                    dropped.add(entry);
                }
            }
            // One change; removeIf would report each removed entry separately
            shown.removeAll(dropped);
            changed = true;
        }
        if (!added.isEmpty()) {
            shown.addAll(added);
            changed = true;
        }
        entriesByKey.clear();
        for (CaptureStatsEntry entry : current) {
            entriesByKey.put(new EntryKey(entry.getHost(), entry.getPort()), entry);
        }
        entries = shown;
        originals = null;
        return changed;
    }

    private static boolean sameValues(CaptureStatsEntry a, CaptureStatsEntry b) {
        return a.getCount() == b.getCount() && a.getLastAccess() == b.getLastAccess()
                && a.getFilterResult().equals(b.getFilterResult()) && a.getFrom().equals(b.getFrom())
                && a.getDirections().equals(b.getDirections()) && a.getLastDirection() == b.getLastDirection()
                && a.getAccess() == b.getAccess() && a.isRuleMatched() == b.isRuleMatched();
    }

    /** Removes every entry, shown or not; goes live again */
    void clear() {
        originals = null;
        entries = shown;
        shown.clear();
        entriesByKey.clear();
    }

    /**
     * Removes a shown entry right away, frozen or not: an explicit request. It reappears, counting from 1, only if
     * its host:port is accessed again.
     */
    void remove(CaptureStatsEntry shownEntry) {
        EntryKey key = new EntryKey(shownEntry.getHost(), shownEntry.getPort());
        shown.remove(shownEntry);
        CaptureStatsEntry counted = entriesByKey.get(key);
        IdentityHashMap<CaptureStatsEntry, CaptureStatsEntry> copiesOf = originals;
        // Only the shown entry's own copy: a host:port dropped and counted again since the freeze is another entry
        boolean same = counted == shownEntry || (copiesOf != null && counted != null && copiesOf.get(counted) == shownEntry);
        if (counted != null && same) {
            entriesByKey.remove(key);
            if (copiesOf != null) {
                entries.remove(counted);
            }
        }
    }

    /**
     * Gives every entry the result the current rules give.
     * @return whether the sorted view must re-sort; never while frozen, as only the copies change
     */
    boolean reevaluate(CaptureForm.RuleEvaluator evaluator) {
        for (CaptureStatsEntry entry : entries) {
            entry.reevaluate(evaluator.evaluate(entry.getHost(), entry.getPort(), entry.getLastDirection()));
        }
        return !isFrozen();
    }

    /** Removes the entries {@code filteredOut} matches; from the shown list only when live */
    void removeIf(Predicate<CaptureStatsEntry> filteredOut) {
        entries.removeIf(entry -> {
            boolean remove = filteredOut.test(entry);
            if (remove) {
                entriesByKey.remove(new EntryKey(entry.getHost(), entry.getPort()));
            }
            return remove;
        });
    }

    /** The entries statistics count on, in creation order; for tests */
    List<CaptureStatsEntry> counted() {
        return Collections.unmodifiableList(entries);
    }

    /** The counted entry for host:port, or null; for tests */
    @Nullable CaptureStatsEntry countedEntry(String host, int port) {
        return entriesByKey.get(new EntryKey(host, port));
    }
}
