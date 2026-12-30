package com.flower.net.ruler.forms.traffic;

import com.flower.net.config.access.Access;
import com.flower.net.conntrack.allowdenylist.AddressFilterList;
import com.flower.net.conntrack.allowdenylist.ImmutableAddressFilterList;
import com.flower.net.conntrack.allowdenylist.ImmutableAddressRecord;
import org.junit.jupiter.api.Test;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.prefs.AbstractPreferences;
import java.util.prefs.Preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuleListsPreferencesTest {
    /** In memory, so tests never touch the user's real preferences; enforces the value length limit like the JDK's */
    static final class MemoryPreferences extends AbstractPreferences {
        final Map<String, String> values = new HashMap<>();

        MemoryPreferences() {
            super(null, "");
        }

        @Override protected void putSpi(String key, String value) { values.put(key, value); }
        @Override protected @Nullable String getSpi(String key) { return values.get(key); }
        @Override protected void removeSpi(String key) { values.remove(key); }
        @Override protected void removeNodeSpi() { values.clear(); }
        @Override protected String[] keysSpi() { return values.keySet().toArray(new String[0]); }
        @Override protected String[] childrenNamesSpi() { return new String[0]; }
        @Override protected AbstractPreferences childSpi(String name) { throw new UnsupportedOperationException(); }
        @Override protected void syncSpi() {}
        @Override protected void flushSpi() {}
    }

    static String rules(int length, char filler) {
        StringBuilder text = new StringBuilder("---\naddressRecords:\n");
        while (text.length() < length) {
            text.append(filler);
        }
        return text.toString();
    }

    static void store(Preferences node, Map<String, String> values) {
        values.forEach(node::put);
    }

    @Test
    void smallRulesAreStoredAsBefore() {
        String yaml = rules(500, 'a');
        Map<String, String> values = RuleListsPreferences.storedValues("untitled.0", yaml, Set.of());
        assertEquals(Map.of("untitled.0", yaml), values);

        MemoryPreferences node = new MemoryPreferences();
        store(node, values);
        assertEquals(yaml, RuleListsPreferences.readRules(node, "untitled.0"));
        assertNull(RuleListsPreferences.readRules(node, "untitled.1"));
    }

    @Test
    void largeRulesRoundTripThroughChunks() {
        // The size the benchmark's auto-add run produced
        String yaml = rules(576_143, 'b');
        Map<String, String> values = RuleListsPreferences.storedValues("untitled.3", yaml, Set.of());
        assertEquals(71 + 1, values.size());
        for (String value : values.values()) {
            assertTrue(value.length() <= Preferences.MAX_VALUE_LENGTH);
        }
        // The manifest is written last
        assertEquals("untitled.3", List.copyOf(values.keySet()).get(values.size() - 1));

        MemoryPreferences node = new MemoryPreferences();
        store(node, values);
        assertEquals(yaml, RuleListsPreferences.readRules(node, "untitled.3"));
    }

    @Test
    void aNewVersionUsesAnUnusedGenerationSoTheOldOneStaysReadable() throws Exception {
        MemoryPreferences node = new MemoryPreferences();
        String oldYaml = rules(20_000, 'o');
        store(node, RuleListsPreferences.storedValues("untitled.0", oldYaml, Set.of(node.keys())));

        String newYaml = rules(30_000, 'n');
        Map<String, String> newValues = RuleListsPreferences.storedValues("untitled.0", newYaml, Set.of(node.keys()));
        for (String key : newValues.keySet()) {
            if (!key.equals("untitled.0")) {
                assertTrue(key.startsWith("untitled.0.1."), key);
            }
        }

        // Interrupted before the manifest: the old version is still what's read
        newValues.forEach((key, value) -> {
            if (!key.equals("untitled.0")) {
                node.put(key, value);
            }
        });
        assertEquals(oldYaml, RuleListsPreferences.readRules(node, "untitled.0"));

        node.put("untitled.0", newValues.get("untitled.0"));
        assertEquals(newYaml, RuleListsPreferences.readRules(node, "untitled.0"));
    }

    @Test
    void missingChunkOrBadManifestIsAnError() {
        MemoryPreferences node = new MemoryPreferences();
        store(node, RuleListsPreferences.storedValues("untitled.0", rules(20_000, 'x'), Set.of()));
        node.remove("untitled.0.0.1");
        assertThrows(IllegalStateException.class, () -> RuleListsPreferences.readRules(node, "untitled.0"));

        node.put("untitled.1", RuleListsPreferences.CHUNKED_MARKER + "garbage");
        assertThrows(IllegalStateException.class, () -> RuleListsPreferences.readRules(node, "untitled.1"));
    }

    @Test
    void neverSplitsASurrogatePair() {
        StringBuilder text = new StringBuilder();
        // Puts the pair across the first chunk boundary
        while (text.length() < RuleListsPreferences.CHUNK_LENGTH - 1) {
            text.append('a');
        }
        text.append("\uD83D\uDE00").append("tail");
        List<String> chunks = RuleListsPreferences.split(text.toString());
        assertEquals(2, chunks.size());
        assertEquals(RuleListsPreferences.CHUNK_LENGTH - 1, chunks.get(0).length());
        assertTrue(chunks.get(1).startsWith("\uD83D\uDE00"));
        assertEquals(text.toString(), String.join("", chunks));
    }

    @Test
    void rulesThatLookLikeAManifestAreChunkedRatherThanMisread() {
        String yaml = RuleListsPreferences.CHUNKED_MARKER + "generation=0 chunks=1";
        MemoryPreferences node = new MemoryPreferences();
        store(node, RuleListsPreferences.storedValues("untitled.0", yaml, Set.of()));
        assertEquals(yaml, RuleListsPreferences.readRules(node, "untitled.0"));
    }

    @Test
    void chunkKeysBelongToTheirList() {
        assertEquals("untitled.4", RuleListsPreferences.listKeyOf("untitled.4"));
        assertEquals("untitled.4", RuleListsPreferences.listKeyOf("untitled.4.0.12"));
        assertEquals("untitled.10", RuleListsPreferences.listKeyOf("untitled.10.1.0"));
        assertEquals("index", RuleListsPreferences.listKeyOf("index"));
    }

    /** The reproduced data loss: 30,050 rules were over SnakeYAML's default 3 MiB document limit */
    @Test
    void rulesOverTheOldYamlLimitRoundTrip() throws Exception {
        ImmutableAddressFilterList.Builder builder = ImmutableAddressFilterList.builder();
        int rules = 40_000;
        for (int i = 0; i < rules; i++) {
            builder.addAddressRecords(ImmutableAddressRecord.builder()
                    .dstHost("h" + i + ".bench.example").dstPort(443).access(Access.ALLOW)
                    .creationTimestamp(1_700_000_000_000L + i).isWildcard(false).build());
        }
        String yaml = RuleListForm.YAML_MAPPER.writeValueAsString(builder.build());
        assertTrue(yaml.codePointCount(0, yaml.length()) > 3 * 1024 * 1024, "length " + yaml.length());

        MemoryPreferences node = new MemoryPreferences();
        store(node, RuleListsPreferences.storedValues("untitled.0", yaml, Set.of()));
        String stored = RuleListsPreferences.readRules(node, "untitled.0");
        assertEquals(yaml, stored);
        assertEquals(rules, RuleListsPreferences.parseRules(stored).addressRecords().size());
    }

    @Test
    void quarantineKeepsEveryStoredValueReadable() throws Exception {
        MemoryPreferences node = new MemoryPreferences();
        String yaml = rules(20_000, 'q');
        store(node, RuleListsPreferences.storedValues("untitled.2", yaml, Set.of()));
        node.put("untitled.20", "another list");

        String prefix = RuleListsPreferences.quarantine(node, "untitled.2", "My list", true);
        assertEquals("unreadable.0.", prefix);
        assertEquals(yaml, RuleListsPreferences.readRules(node, prefix + "untitled.2"));
        assertEquals("My list", node.get(prefix + RuleListsPreferences.UNREADABLE_NAME, null));
        assertEquals("true", node.get(prefix + RuleListsPreferences.UNREADABLE_ACTIVE, null));
        // Only that list's keys: untitled.20 is another list
        assertNull(node.get(prefix + "untitled.20", null));
        // The originals are left alone (the next save removes them; the copy stays)
        assertEquals(yaml, RuleListsPreferences.readRules(node, "untitled.2"));

        assertEquals("unreadable.1.", RuleListsPreferences.quarantine(node, "untitled.20", "Other", false));
        assertEquals("unreadable.1.", RuleListsPreferences.unreadablePrefixOf("unreadable.1.untitled.20"));
        assertEquals("unreadable.0.", RuleListsPreferences.unreadablePrefixOf("unreadable.0.untitled.2.0.3"));
        assertNull(RuleListsPreferences.unreadablePrefixOf("untitled.2"));
    }

    @Test
    void malformedIndexesAreRejectedWithoutThrowing() {
        for (String indexYaml : List.of("lists: null", "lists:\n- null", "lists:\n- key: untitled.0", "", "{{{not yaml")) {
            MemoryPreferences node = new MemoryPreferences();
            node.put(RuleListsPreferences.INDEX_KEY, indexYaml);
            List<String> problems = new java.util.ArrayList<>();
            assertEquals(List.of(), RuleListsPreferences.readIndex(node, problems), indexYaml);
            assertEquals(1, problems.size(), indexYaml);
        }
        MemoryPreferences node = new MemoryPreferences();
        node.put(RuleListsPreferences.INDEX_KEY, "lists:\n- type: UNTITLED\n  key: untitled.0\n  name: A\n  active: true");
        List<String> problems = new java.util.ArrayList<>();
        assertEquals(1, RuleListsPreferences.readIndex(node, problems).size());
        assertTrue(problems.isEmpty());
    }

    /** The reviewer's case: the index refers to untitled.1, the rules are under untitled.0 */
    @Test
    void storedListsNoRestoredListOwnsAreKept() throws Exception {
        MemoryPreferences node = new MemoryPreferences();
        String owned = rules(500, 'o');
        String orphan = rules(20_000, 'r');
        store(node, RuleListsPreferences.storedValues("untitled.1", owned, Set.of()));
        store(node, RuleListsPreferences.storedValues("untitled.0", orphan, Set.of()));

        List<String> problems = new java.util.ArrayList<>();
        RuleListsPreferences.quarantineUnclaimed(node, Set.of("untitled.1"), problems);
        assertTrue(problems.isEmpty());
        assertEquals(orphan, RuleListsPreferences.readRules(node, "unreadable.0.untitled.0"));
        assertNull(node.get("unreadable.0.untitled.1", null));
        assertNull(node.get("unreadable.1.untitled.0", null));

        // A second start before any save removed the original: no second copy
        RuleListsPreferences.quarantineUnclaimed(node, Set.of("untitled.1"), problems);
        long copies = java.util.Arrays.stream(node.keys()).filter(k -> k.startsWith("unreadable.1.")).count();
        assertEquals(0, copies);
    }

    static String realRules(int count, String hostPrefix) throws Exception {
        ImmutableAddressFilterList.Builder builder = ImmutableAddressFilterList.builder();
        for (int i = 0; i < count; i++) {
            builder.addAddressRecords(ImmutableAddressRecord.builder()
                    .dstHost(hostPrefix + i + ".example").dstPort(443).access(Access.ALLOW)
                    .creationTimestamp(1_700_000_000_000L + i).isWildcard(false).build());
        }
        return RuleListForm.YAML_MAPPER.writeValueAsString(builder.build());
    }

    /** The reviewer's case: the manifest is gone, every chunk is still there */
    @Test
    void chunksWithoutTheirManifestAreKeptAndReassembled() throws Exception {
        MemoryPreferences node = new MemoryPreferences();
        String yaml = realRules(2_000, "h");
        store(node, RuleListsPreferences.storedValues("untitled.0", yaml, Set.of()));
        node.remove("untitled.0");

        List<String> problems = new java.util.ArrayList<>();
        RuleListsPreferences.quarantineUnclaimed(node, Set.of(), problems);
        assertTrue(problems.isEmpty());
        long copied = java.util.Arrays.stream(node.keys()).filter(k -> k.startsWith("unreadable.0.untitled.0.")).count();
        assertTrue(copied > 1, "chunks copied: " + copied);

        Map<Integer, AddressFilterList> generations = RuleListsPreferences.reassembleChunks(node, "unreadable.0.untitled.0");
        assertEquals(Set.of(0), generations.keySet());
        assertEquals(2_000, generations.get(0).addressRecords().size());
    }

    /**
     * The reviewer's case: generation numbers alternate, so generation 0 can be newer than generation 1. Every readable
     * generation is returned; none is preferred.
     */
    @Test
    void reassemblyReturnsEveryCompleteGenerationAndRefusesGaps() throws Exception {
        MemoryPreferences node = new MemoryPreferences();
        store(node, RuleListsPreferences.storedValues("untitled.0", realRules(1_000, "first"), Set.of()));
        store(node, RuleListsPreferences.storedValues("untitled.0", realRules(1_500, "second"), Set.of(node.keys())));
        // A third save reuses generation 0 once its old chunks are gone
        for (String key : node.keys()) {
            if (key.startsWith("untitled.0.0.")) {
                node.remove(key);
            }
        }
        store(node, RuleListsPreferences.storedValues("untitled.0", realRules(2_000, "third"), Set.of(node.keys())));
        assertTrue(node.get("untitled.0.0.0", null) != null);
        node.remove("untitled.0");

        Map<Integer, AddressFilterList> generations = RuleListsPreferences.reassembleChunks(node, "untitled.0");
        assertEquals(Set.of(0, 1), generations.keySet());
        assertEquals(2_000, generations.get(0).addressRecords().size());
        assertEquals("third0.example", generations.get(0).addressRecords().get(0).dstHost());
        assertEquals(1_500, generations.get(1).addressRecords().size());

        // A gap leaves that generation out
        node.remove("untitled.0.1.1");
        assertEquals(Set.of(0), RuleListsPreferences.reassembleChunks(node, "untitled.0").keySet());

        node.remove("untitled.0.0.0");
        assertThrows(IllegalStateException.class, () -> RuleListsPreferences.reassembleChunks(node, "untitled.0"));
        assertThrows(IllegalStateException.class, () -> RuleListsPreferences.reassembleChunks(node, "untitled.9"));
    }

    /**
     * The reviewer's case: in a kept copy without a manifest, version 1 is complete and version 0 lost a chunk.
     * Saving the list recovered from version 1 must remove only version 1's keys; version 0's chunks and the copy's
     * name and state stay, to be retried at the next start.
     */
    @Test
    void savingARecoveredVersionKeepsAnIncompleteOne() throws Exception {
        MemoryPreferences node = new MemoryPreferences();
        store(node, RuleListsPreferences.storedValues("untitled.0", realRules(1_000, "v0-"), Set.of()));
        store(node, RuleListsPreferences.storedValues("untitled.0", realRules(1_500, "v1-"), Set.of(node.keys())));
        node.remove("untitled.0");
        node.remove("untitled.0.0.1");
        String prefix = RuleListsPreferences.quarantine(node, "untitled.0", "List", true);
        String kept = prefix + "untitled.0";

        Map<Integer, AddressFilterList> generations = RuleListsPreferences.reassembleChunks(node, kept);
        assertEquals(Set.of(1), generations.keySet());
        Set<String> keys = Set.of(node.keys());
        Set<String> used = RuleListsPreferences.generationKeys(keys, kept, 1);

        Set<String> remove = RuleListsPreferences.keptKeysToRemove(keys, Set.of(prefix), used);
        assertEquals(used, remove);
        remove.forEach(node::remove);

        Set<String> version0 = RuleListsPreferences.generationKeys(Set.of(node.keys()), kept, 0);
        assertEquals(RuleListsPreferences.generationKeys(keys, kept, 0), version0);
        assertTrue(version0.size() > 1, "version 0 chunks left: " + version0.size());
        assertEquals("List", node.get(prefix + RuleListsPreferences.UNREADABLE_NAME, null));
        // Still kept, still unreadable on its own
        assertThrows(IllegalStateException.class, () -> RuleListsPreferences.reassembleChunks(node, kept));
    }

    @Test
    void aFullyRecoveredCopyIsRemovedWithItsNameAndState() throws Exception {
        MemoryPreferences node = new MemoryPreferences();
        store(node, RuleListsPreferences.storedValues("untitled.0", realRules(1_000, "a"), Set.of()));
        String prefix = RuleListsPreferences.quarantine(node, "untitled.0", "List", false);
        Set<String> keys = Set.of(node.keys());
        Set<String> used = new java.util.HashSet<>(RuleListsPreferences.generationKeys(keys, prefix + "untitled.0", 0));
        used.add(prefix + "untitled.0");

        Set<String> remove = RuleListsPreferences.keptKeysToRemove(keys, Set.of(prefix), used);
        for (String key : keys) {
            assertEquals(key.startsWith(prefix), remove.contains(key), key);
        }
        // A copy whose recovered lists aren't all saved yet loses nothing
        assertEquals(Set.of(), RuleListsPreferences.keptKeysToRemove(keys, Set.of(), used));
    }
}
