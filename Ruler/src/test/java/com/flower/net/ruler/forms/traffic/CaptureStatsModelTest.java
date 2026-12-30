package com.flower.net.ruler.forms.traffic;

import com.flower.net.config.access.Access;
import com.flower.net.conntrack.TrafficDirection;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static com.flower.net.ruler.forms.traffic.CaptureStatsBatchTest.describe;
import static com.flower.net.ruler.forms.traffic.CaptureStatsBatchTest.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaptureStatsModelTest {
    static CapturedRequest req(String host, long timestamp) {
        return request(host, 443, timestamp, Access.ALLOW, false, TrafficDirection.OUT, 40000);
    }

    static CapturedRequest req(String host, long timestamp, Access access, TrafficDirection direction) {
        return request(host, 443, timestamp, access, false, direction, 40000);
    }

    static CaptureStatsModel model() {
        return new CaptureStatsModel(FXCollections.observableArrayList());
    }

    static CaptureStatsEntry shown(CaptureStatsModel model, String host) {
        return model.shown.stream().filter(entry -> entry.getHost().equals(host)).findFirst().orElseThrow();
    }

    /** Every shown entry is the counted one for its host:port, and nothing else is counted */
    static void assertLiveAndIndexed(CaptureStatsModel model) {
        assertFalse(model.isFrozen());
        assertEquals(model.shown, model.counted());
        for (CaptureStatsEntry entry : model.shown) {
            assertSame(entry, model.countedEntry(entry.getHost(), entry.getPort()));
        }
    }

    @Test
    void frozenShownEntriesDontChangeWhileStatisticsCountOn() {
        CaptureStatsModel model = model();
        model.add(List.of(req("a", 1), req("b", 2), req("c", 3)), 3);
        List<String> before = describe(model.shown);
        List<CaptureStatsEntry> identities = List.copyOf(model.shown);
        AtomicInteger listChanges = new AtomicInteger();
        model.shown.addListener((ListChangeListener<CaptureStatsEntry>) change -> listChanges.incrementAndGet());

        model.freeze();
        assertTrue(model.isFrozen());
        // Updates a and c, adds d and e, which drop b and then a (least recently accessed)
        assertFalse(model.add(List.of(req("a", 4), req("c", 5), req("d", 6), req("c", 7)), 3));
        assertFalse(model.add(List.of(req("e", 8)), 3));

        assertEquals(0, listChanges.get());
        assertEquals(before, describe(model.shown));
        for (int i = 0; i < identities.size(); i++) {
            assertSame(identities.get(i), model.shown.get(i));
        }
        assertEquals(List.of("c:443 count=3", "d:443 count=1", "e:443 count=1"),
                model.counted().stream().map(entry -> entry.getHost() + ":" + entry.getPort() + " count=" + entry.getCount()).toList());
        assertNull(model.countedEntry("a", 443));
        assertNull(model.countedEntry("b", 443));
    }

    @Test
    void resumeShowsEverythingInOneRemovalAndOneAdditionAndKeepsIdentities() {
        CaptureStatsModel model = model();
        model.add(List.of(req("a", 1), req("b", 2), req("c", 3)), 3);
        CaptureStatsEntry c = shown(model, "c");

        model.freeze();
        model.add(List.of(req("a", 4), req("c", 5), req("d", 6), req("c", 7), req("e", 8)), 3);
        AtomicInteger events = new AtomicInteger();
        model.shown.addListener((ListChangeListener<CaptureStatsEntry>) change -> events.incrementAndGet());

        assertTrue(model.resume());
        assertTrue(events.get() <= 2, "list change events: " + events.get());
        assertEquals(List.of("c", "d", "e"), model.shown.stream().map(CaptureStatsEntry::getHost).toList());
        // c survived the freeze: the same object, with the values counted meanwhile
        assertSame(c, model.shown.get(0));
        assertEquals(3, c.getCount());
        assertEquals(7, c.getLastAccess());
        assertLiveAndIndexed(model);
    }

    @Test
    void anEntryDroppedWhileFrozenStaysShownAndComesBackAsANewEntry() {
        CaptureStatsModel model = model();
        model.add(List.of(req("selected", 1), req("b", 2)), 2);
        CaptureStatsEntry selected = shown(model, "selected");

        model.freeze();
        model.add(List.of(req("c", 3), req("d", 4)), 2);
        // Dropped from the statistics, but still shown as it was: an action on it uses exactly this host and port
        assertNull(model.countedEntry("selected", 443));
        assertTrue(model.shown.contains(selected));
        assertEquals("selected", selected.getHost());
        assertEquals(443, selected.getPort());
        assertEquals(1, selected.getCount());

        // Accessed again while frozen: counts from 1 as a new entry, as it would have live
        model.add(List.of(req("selected", 5)), 2);
        CaptureStatsEntry again = model.countedEntry("selected", 443);
        assertNotNull(again);
        assertEquals(1, again.getCount());

        model.resume();
        assertFalse(model.shown.contains(selected));
        CaptureStatsEntry shownAgain = shown(model, "selected");
        assertNotSame(selected, shownAgain);
        assertEquals(1, shownAgain.getCount());
        assertEquals(5, shownAgain.getLastAccess());
        assertLiveAndIndexed(model);
    }

    @Test
    void removingWhileFrozenRemovesOnlyThatEntry() {
        CaptureStatsModel model = model();
        model.add(List.of(req("a", 1), req("b", 2), req("c", 3)), 3);
        CaptureStatsEntry a = shown(model, "a");
        CaptureStatsEntry b = shown(model, "b");

        model.freeze();
        model.add(List.of(req("b", 4)), 3);
        model.remove(b);
        assertFalse(model.shown.contains(b));
        assertNull(model.countedEntry("b", 443));

        // e drops a (least recently accessed), which is then counted again as a new entry while frozen;
        // removing the stale shown a leaves the new one counting
        model.add(List.of(req("d", 5), req("e", 6), req("a", 7)), 3);
        assertEquals(1, model.countedEntry("a", 443).getCount());
        model.remove(a);
        assertFalse(model.shown.contains(a));
        assertNotNull(model.countedEntry("a", 443));

        model.resume();
        assertEquals(List.of("d", "e", "a"), model.shown.stream().map(CaptureStatsEntry::getHost).toList());
        assertEquals(1, shown(model, "a").getCount());
        assertLiveAndIndexed(model);
    }

    @Test
    void ruleChangesWhileFrozenReachTheTableOnResume() {
        CaptureStatsModel model = model();
        model.add(List.of(req("a", 1), req("b", 2)), 10);
        CaptureStatsEntry a = shown(model, "a");
        String shownResult = a.getFilterResult();

        model.freeze();
        CaptureForm.RuleEvaluator denyAll = (host, port, direction) -> new CheckResult(Access.DENY, false, true, false);
        assertFalse(model.reevaluate(denyAll));
        assertEquals(Access.ALLOW, a.getAccess());
        assertEquals(shownResult, a.getFilterResult());
        // A capture filter that drops b: the counted copy goes, the shown b stays until resume
        model.removeIf(entry -> entry.getHost().equals("b"));
        assertEquals(2, model.shown.size());

        assertTrue(model.resume());
        assertSame(a, model.shown.get(0));
        assertEquals(Access.DENY, a.getAccess());
        assertTrue(a.isRuleMatched());
        assertEquals(List.of("a"), model.shown.stream().map(CaptureStatsEntry::getHost).toList());
        assertLiveAndIndexed(model);
    }

    @Test
    void clearWhileFrozenGoesLive() {
        CaptureStatsModel model = model();
        model.add(List.of(req("a", 1)), 10);
        model.freeze();
        model.add(List.of(req("b", 2)), 10);

        model.clear();
        assertTrue(model.shown.isEmpty());
        assertLiveAndIndexed(model);
        model.add(List.of(req("c", 3)), 10);
        assertEquals(List.of("c"), model.shown.stream().map(CaptureStatsEntry::getHost).toList());
        assertFalse(model.resume());
    }

    @Test
    void resumeWithNothingNewChangesNothing() {
        CaptureStatsModel model = model();
        model.add(List.of(req("a", 1)), 10);
        AtomicInteger events = new AtomicInteger();
        model.shown.addListener((ListChangeListener<CaptureStatsEntry>) change -> events.incrementAndGet());
        model.freeze();
        assertFalse(model.resume());
        assertEquals(0, events.get());
        assertFalse(model.resume());
    }

    /**
     * Sustained random traffic with random freezes, compared with a model that's never frozen: whenever live, both
     * show the same entries, in the same order, with the same values. While frozen, nothing piles up: the counted
     * entries never outnumber the limit.
     */
    @Test
    void repeatedFreezesUnderSustainedTrafficEndUpExactlyAsLive() {
        Random random = new Random(42);
        TrafficDirection[] directions = TrafficDirection.values();
        Access[] accesses = Access.values();
        for (int round = 0; round < 200; round++) {
            int keys = 1 + random.nextInt(30);
            int max = 1 + random.nextInt(12);
            CaptureStatsModel frozenSometimes = model();
            CaptureStatsModel neverFrozen = model();
            long timestamp = 0;
            IdentityHashMap<CaptureStatsEntry, Boolean> shownAtFreeze = new IdentityHashMap<>();
            for (int step = 0; step < 60; step++) {
                int action = random.nextInt(10);
                if (action == 0 && !frozenSometimes.isFrozen()) {
                    shownAtFreeze.clear();
                    frozenSometimes.shown.forEach(entry -> shownAtFreeze.put(entry, true));
                    frozenSometimes.freeze();
                } else if (action == 1 && frozenSometimes.isFrozen()) {
                    frozenSometimes.resume();
                    // Every entry shown before the freeze is either gone or still the very same object
                    for (CaptureStatsEntry old : shownAtFreeze.keySet()) {
                        CaptureStatsEntry now = frozenSometimes.countedEntry(old.getHost(), old.getPort());
                        assertTrue(now == old || !frozenSometimes.shown.contains(old));
                    }
                } else {
                    List<CapturedRequest> batch = new ArrayList<>();
                    for (int i = 0, n = random.nextInt(8); i < n; i++) {
                        // Mostly increasing timestamps, with some ties and some going back
                        timestamp += random.nextInt(4) - 1;
                        batch.add(req("h" + random.nextInt(keys), timestamp,
                                accesses[random.nextInt(accesses.length)], directions[random.nextInt(directions.length)]));
                    }
                    frozenSometimes.add(batch, max);
                    neverFrozen.add(batch, max);
                }
                assertTrue(frozenSometimes.counted().size() <= max);
                if (!frozenSometimes.isFrozen()) {
                    assertEquals(describe(neverFrozen.shown), describe(frozenSometimes.shown), "round " + round);
                    assertLiveAndIndexed(frozenSometimes);
                } else {
                    assertEquals(describe(neverFrozen.shown), describe(frozenSometimes.counted()), "round " + round);
                }
            }
            frozenSometimes.resume();
            assertEquals(describe(neverFrozen.shown), describe(frozenSometimes.shown), "round " + round);
            assertLiveAndIndexed(frozenSometimes);
        }
    }
}
