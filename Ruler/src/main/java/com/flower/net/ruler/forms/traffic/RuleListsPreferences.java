package com.flower.net.ruler.forms.traffic;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.flower.net.conntrack.allowdenylist.AddressFilterList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.flower.net.ruler.forms.traffic.RuleListForm.YAML_MAPPER;
import static com.google.common.base.Preconditions.checkNotNull;

/**
 * Persists rule list tabs across restarts in a dedicated child node ({@value #NODE_NAME}) of the app's preferences node:
 * <ul>
 *   <li>{@value #INDEX_KEY} - all lists in tab order: file reference for file-based lists, key reference for untitled ones;</li>
 *   <li>{@value #UNTITLED_KEY_PREFIX}N - rules of an untitled list. The key sticks to the list for its lifetime, so if
 *   the current version can't be saved, the previously saved one is kept and restored. Values are limited to
 *   {@link Preferences#MAX_VALUE_LENGTH} chars: rules that fit are stored there as they are; larger ones are split
 *   into chunks {@value #UNTITLED_KEY_PREFIX}N.G.I (generation G, chunk I), and the list's key holds a manifest
 *   ({@value #CHUNKED_MARKER}...) naming the generation and chunk count. Each save writes a generation not in use,
 *   so until the manifest switches over, the previous version stays readable.</li>
 * </ul>
 * File-based lists are re-read from their files on restore. Every save removes all keys not referenced
 * by the new index, so nothing is left dangling.
 */
class RuleListsPreferences {
    final static Logger LOGGER = LoggerFactory.getLogger(RuleListsPreferences.class);

    static final String NODE_NAME = "ruleLists";
    static final String INDEX_KEY = "index";
    static final String UNTITLED_KEY_PREFIX = "untitled.";
    /** Kept copies of lists that couldn't be read: {@value}N.untitled.M[.G.I], plus the list's name and state */
    static final String UNREADABLE_PREFIX = "unreadable.";
    static final String UNREADABLE_NAME = "name";
    static final String UNREADABLE_ACTIVE = "active";
    /**
     * Starts the manifest of a list stored in chunks. A YAML comment, so a version without chunk support reads the
     * list as empty instead of failing to read the index.
     */
    static final String CHUNKED_MARKER = "# flower-chunked-v1 ";
    static final Pattern MANIFEST = Pattern.compile(Pattern.quote(CHUNKED_MARKER) + "generation=(\\d+) chunks=(\\d+)");
    /** Longest chunk: the value limit (a chunk ends one char early rather than split a surrogate pair) */
    static final int CHUNK_LENGTH = Preferences.MAX_VALUE_LENGTH;
    /** Sanity limit when reading a manifest: about 800 MB of rules */
    static final int MAX_CHUNKS = 100_000;

    enum EntryType { FILE, UNTITLED }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Entry(EntryType type, @Nullable String file, @Nullable String key, @Nullable String name, boolean active) {}

    record Index(List<Entry> lists) {}

    /** @param appPreferences the app's own node, so apps sharing a machine keep separate rule lists */
    static Preferences node(Preferences appPreferences) {
        return appPreferences.node(NODE_NAME);
    }

    /** Restore lists in saved order; see {@link #load(Preferences, List)}. */
    static List<RuleListForm> load(Preferences node) {
        return load(node, new ArrayList<>());
    }

    /**
     * Restore lists in saved order. Never fails: unreadable files become placeholders, and untitled lists whose stored
     * rules can't be read start empty. Stored rules that can't be read are never lost: they are copied to
     * {@value #UNREADABLE_PREFIX} keys, which saving keeps, and every load tries to read them again; once they can be
     * read, they come back as an extra list marked "(recovered)", and their copy is removed when that list is saved.
     * @param problems receives a message for each list that couldn't be read or was recovered, for the user
     */
    static List<RuleListForm> load(Preferences node, List<String> problems) {
        List<RuleListForm> ruleLists = new ArrayList<>();
        /* Copies made by this load of lists that failed to read: reading them again now would fail the same way */
        Set<String> quarantinedNow = new HashSet<>();
        /* Stored list keys that restored lists own or that were copied already; anything else is kept for recovery */
        Set<String> claimedKeys = new HashSet<>();

        for (Entry entry : readIndex(node, problems)) {
            try {
                restoreEntry(node, entry, ruleLists, claimedKeys, quarantinedNow, problems);
            } catch (Exception e) {
                // Its stored rules, if any, stay unclaimed and are kept for recovery below
                LOGGER.error("Can't restore rule list entry {}", entry, e);
                problems.add("A saved rule list couldn't be restored: " + e);
            }
        }

        quarantineUnclaimed(node, claimedKeys, problems);
        recoverUnreadable(node, quarantinedNow, ruleLists, problems);
        return ruleLists;
    }

    /**
     * The index entries, or none if there is no index or it is unreadable or malformed (stored lists are then kept
     * for recovery, as nothing claims them).
     */
    static List<Entry> readIndex(Preferences node, List<String> problems) {
        String indexYaml = node.get(INDEX_KEY, null);
        if (indexYaml == null) {
            return List.of();
        }
        String error;
        try {
            Index index = YAML_MAPPER.readValue(indexYaml, Index.class);
            error = validate(index);
            if (error == null) {
                return checkNotNull(index).lists();
            }
        } catch (Exception e) {
            error = e.toString();
        }
        LOGGER.error("Can't read rule lists index from preferences ({}); keeping the stored lists for recovery", error);
        problems.add("The list of saved rule lists couldn't be read (" + error + "). Saved untitled lists are restored as"
                + " \"(recovered)\" lists where possible; their stored data is kept until they are saved.");
        return List.of();
    }

    /** @return what's wrong with the index, or null if it can be used */
    static @Nullable String validate(@Nullable Index index) {
        if (index == null) {
            return "empty index";
        }
        if (index.lists() == null) {
            return "index has no lists";
        }
        for (Entry entry : index.lists()) {
            if (entry == null) {
                return "index has an empty entry";
            }
            if (entry.type() == null) {
                return "index entry without a type";
            }
        }
        return null;
    }

    static void restoreEntry(Preferences node, Entry entry, List<RuleListForm> ruleLists, Set<String> claimedKeys,
                             Set<String> quarantinedNow, List<String> problems) {
        switch (entry.type()) {
            case FILE -> {
                if (entry.file() == null) {
                    LOGGER.warn("Skipping file-based rule list entry without a file");
                    return;
                }
                File file = new File(entry.file());
                RuleListForm ruleList;
                try {
                    ruleList = RuleListForm.fromFile(file);
                    ruleList.setActive(entry.active());
                } catch (Exception e) {
                    LOGGER.warn("Can't load rule list from {}, restoring a placeholder", file.getPath(), e);
                    ruleList = RuleListForm.fileNotFound(file);
                }
                ruleLists.add(ruleList);
            }
            case UNTITLED -> {
                String name = entry.name() == null ? TrafficControlForm.UNTITLED_LIST_NAME.trim() : entry.name();
                String key = entry.key();
                AddressFilterList rules = null;
                boolean stored = false;
                if (key != null && !key.startsWith(UNTITLED_KEY_PREFIX)) {
                    LOGGER.warn("Untitled list \"{}\" refers to {}, which isn't a list key; restoring it empty", name, key);
                    problems.add("Rule list \"" + name + "\" refers to saved rules under an unexpected key and starts empty.");
                } else if (key != null && claimedKeys.contains(key)) {
                    // Two entries for the same stored rules would overwrite each other's changes; the first keeps them
                    LOGGER.warn("Untitled list \"{}\" refers to {}, which another list owns; restoring it empty", name, key);
                    problems.add("Rule list \"" + name + "\" refers to the same saved rules as another list and starts empty.");
                } else if (key != null) {
                    try {
                        String rulesYaml = readRules(node, key);
                        if (rulesYaml == null) {
                            LOGGER.warn("Rules for untitled list \"{}\" not found under {}, restoring it empty", name, key);
                            problems.add("The saved rules of \"" + name + "\" weren't found; it starts empty. Saved rules"
                                    + " that no list refers to are offered as \"(recovered)\" lists.");
                        } else {
                            rules = parseRules(rulesYaml);
                            stored = true;
                            claimedKeys.add(key);
                        }
                    } catch (Exception e) {
                        LOGGER.error("Can't read rules for untitled list \"{}\"; restoring it empty and keeping the"
                                + " stored rules for recovery", name, e);
                        rules = null;
                        try {
                            quarantinedNow.add(quarantine(node, key, name, entry.active()));
                            claimedKeys.add(key);
                            problems.add("Rule list \"" + name + "\" couldn't be read and starts empty. Its saved rules"
                                    + " are kept, and will be offered again as \"" + name + " (recovered)\" once they"
                                    + " can be read. Error: " + e.getMessage());
                        } catch (Exception quarantineError) {
                            // Left unclaimed: the unclaimed pass tries to keep it once more
                            LOGGER.error("Can't keep the stored rules of \"{}\"", name, quarantineError);
                            problems.add("Rule list \"" + name + "\" couldn't be read: " + e.getMessage());
                        }
                    }
                }
                RuleListForm ruleList = RuleListForm.restoreUntitled(name, rules);
                ruleList.setActive(entry.active());
                // Only a list restored from its stored rules owns them; any other gets a new key when saved
                if (stored) {
                    ruleList.preferencesKey = key;
                }
                ruleLists.add(ruleList);
            }
        }
    }

    /**
     * Keeps stored lists that no restored list owns (e.g. the index refers to the wrong key, or couldn't be read, or
     * a list's manifest is gone but its chunks remain): without this, the next save would delete them. Those that can
     * be read are recovered right after.
     */
    static void quarantineUnclaimed(Preferences node, Set<String> claimedKeys, List<String> problems) {
        try {
            // By list key, so a list's chunks are kept even if its own value (the manifest) is missing
            Set<String> listKeys = new TreeSet<>();
            for (String key : node.keys()) {
                if (key.startsWith(UNTITLED_KEY_PREFIX)) {
                    listKeys.add(listKeyOf(key));
                }
            }
            for (String listKey : listKeys) {
                if (!claimedKeys.contains(listKey)) {
                    LOGGER.warn("Stored rule list {} isn't referred to by any restored list; keeping it for recovery", listKey);
                    quarantine(node, listKey, listKey, false);
                }
            }
        } catch (Exception e) {
            LOGGER.error("Can't keep unreferenced stored rule lists", e);
            problems.add("Saved rule lists that no list refers to couldn't be kept for recovery: " + e.getMessage());
        }
    }

    /** @throws IllegalStateException if the YAML has no rules (e.g. a manifest read by mistake) */
    static AddressFilterList parseRules(String rulesYaml) throws java.io.IOException {
        AddressFilterList rules = YAML_MAPPER.readValue(rulesYaml, AddressFilterList.class);
        if (rules == null) {
            throw new IllegalStateException("Stored rules are empty");
        }
        return rules;
    }

    /**
     * Copies everything stored for a list (its value, and chunks if any) under a new {@value #UNREADABLE_PREFIX}N.
     * prefix, with the list's name and on/off state, and flushes.
     * @return the prefix
     */
    static String quarantine(Preferences node, String key, String name, boolean active) throws BackingStoreException {
        Set<String> keys = Set.of(node.keys());
        // Kept already, e.g. by a start that ended before the next save removed the original: don't keep it twice
        String existing = identicalCopy(node, keys, key);
        if (existing != null) {
            return existing;
        }
        int number = 0;
        while (prefixInUse(UNREADABLE_PREFIX + number + ".", keys)) {
            number++;
        }
        String prefix = UNREADABLE_PREFIX + number + ".";
        for (String storedKey : keys) {
            if (storedKey.startsWith(UNTITLED_KEY_PREFIX) && listKeyOf(storedKey).equals(key)) {
                node.put(prefix + storedKey, node.get(storedKey, ""));
            }
        }
        node.put(prefix + UNREADABLE_NAME, name);
        node.put(prefix + UNREADABLE_ACTIVE, Boolean.toString(active));
        node.flush();
        return prefix;
    }

    /** The prefix of a kept copy holding exactly the list's stored keys and values, or null if there is none */
    static @Nullable String identicalCopy(Preferences node, Set<String> keys, String key) {
        Map<String, String> original = new HashMap<>();
        for (String storedKey : keys) {
            if (storedKey.startsWith(UNTITLED_KEY_PREFIX) && listKeyOf(storedKey).equals(key)) {
                original.put(storedKey, node.get(storedKey, ""));
            }
        }
        Map<String, Map<String, String>> copies = new TreeMap<>();
        for (String storedKey : keys) {
            String prefix = unreadablePrefixOf(storedKey);
            if (prefix != null && storedKey.startsWith(prefix + UNTITLED_KEY_PREFIX)) {
                copies.computeIfAbsent(prefix, p -> new HashMap<>())
                        .put(storedKey.substring(prefix.length()), node.get(storedKey, ""));
            }
        }
        for (Map.Entry<String, Map<String, String>> copy : copies.entrySet()) {
            if (copy.getValue().equals(original)) {
                return copy.getKey();
            }
        }
        return null;
    }

    /** Tries to read each kept list again; those that can be read are added as "(recovered)" lists */
    static void recoverUnreadable(Preferences node, Set<String> skip, List<RuleListForm> ruleLists, List<String> problems) {
        Map<String, String> listKeys = new TreeMap<>();
        try {
            for (String key : node.keys()) {
                String prefix = unreadablePrefixOf(key);
                if (prefix != null && !skip.contains(prefix)) {
                    String storedKey = key.substring(prefix.length());
                    if (storedKey.startsWith(UNTITLED_KEY_PREFIX)) {
                        listKeys.put(prefix, listKeyOf(storedKey));
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.error("Can't look for kept rule lists", e);
            return;
        }
        listKeys.forEach((prefix, listKey) -> {
            String name = node.get(prefix + UNREADABLE_NAME, TrafficControlForm.UNTITLED_LIST_NAME.trim());
            try {
                Set<String> keptKeys = Set.of(node.keys());
                String rulesYaml = readRules(node, prefix + listKey);
                if (rulesYaml != null) {
                    // The value, and the chunks of the generation its manifest names, if chunked
                    Set<String> used = new HashSet<>(Set.of(prefix + listKey));
                    Integer generation = manifestGeneration(node.get(prefix + listKey, null));
                    if (generation != null) {
                        used.addAll(generationKeys(keptKeys, prefix + listKey, generation));
                    }
                    addRecovered(ruleLists, name + " (recovered)", parseRules(rulesYaml),
                            Boolean.parseBoolean(node.get(prefix + UNREADABLE_ACTIVE, "false")), prefix, used);
                    problems.add("Rule list \"" + name + "\", which couldn't be read before, was recovered as \""
                            + name + " (recovered)\".");
                } else {
                    // Without a manifest nothing says which generation is the latest: each is offered, all off
                    Map<Integer, AddressFilterList> generations = reassembleChunks(node, prefix + listKey);
                    List<String> names = new ArrayList<>();
                    generations.forEach((generation, rules) -> {
                        String recoveredName = generations.size() == 1
                                ? name + " (recovered)"
                                : name + " (recovered, version " + generation + ")";
                        addRecovered(ruleLists, recoveredName, rules, false, prefix,
                                generationKeys(keptKeys, prefix + listKey, generation));
                        names.add("\"" + recoveredName + "\" (" + rules.addressRecords().size() + " address rules)");
                    });
                    problems.add("Rule list \"" + name + "\" was recovered from saved chunks without their manifest"
                            + (generations.size() == 1 ? " as " : ". It isn't known which of these versions is the"
                            + " latest, so each is restored, turned off: ") + String.join(", ", names) + ".");
                }
                LOGGER.warn("Recovered rule list \"{}\" from {}", name, prefix);
            } catch (Exception e) {
                LOGGER.error("Kept rule list \"{}\" ({}) still can't be read; keeping it", name, prefix, e);
                problems.add("Rule list \"" + name + "\" still can't be read; its saved rules are kept. Error: "
                        + e.getMessage());
            }
        });
    }

    /**
     * @param keptPrefix the kept copy the rules came from
     * @param usedKeys the kept keys the rules were read from: once the list is saved, only these are removed
     */
    static void addRecovered(List<RuleListForm> ruleLists, String name, AddressFilterList rules, boolean active,
                             String keptPrefix, Set<String> usedKeys) {
        RuleListForm ruleList = RuleListForm.restoreUntitled(name, rules);
        ruleList.setActive(active);
        ruleList.recoveredFrom = keptPrefix;
        ruleList.recoveredKeys = Set.copyOf(usedKeys);
        ruleLists.add(ruleList);
    }

    /** The chunk keys of one generation of a list's chunks */
    static Set<String> generationKeys(Set<String> keys, String key, int generation) {
        String prefix = key + "." + generation + ".";
        Set<String> generationKeys = new HashSet<>();
        for (String storedKey : keys) {
            if (storedKey.startsWith(prefix)) {
                generationKeys.add(storedKey);
            }
        }
        return generationKeys;
    }

    /** The generation a manifest names, or null if the value isn't a manifest */
    static @Nullable Integer manifestGeneration(@Nullable String value) {
        if (value == null) {
            return null;
        }
        Matcher manifest = MANIFEST.matcher(value.trim());
        return manifest.matches() ? Integer.valueOf(manifest.group(1)) : null;
    }

    /**
     * The kept-copy keys a save may remove: the keys recovered lists were read from, for copies whose recovered lists
     * are all saved. Anything else in such a copy (e.g. an incomplete generation) stays, and is retried at the next
     * load; the copy's name and state go only with its last stored key.
     * @param donePrefixes kept copies whose open recovered lists are all saved now
     * @param usedKeys the keys those lists were read from
     */
    static Set<String> keptKeysToRemove(Set<String> keys, Set<String> donePrefixes, Set<String> usedKeys) {
        Set<String> remove = new HashSet<>();
        for (String key : keys) {
            String prefix = unreadablePrefixOf(key);
            if (prefix != null && donePrefixes.contains(prefix) && usedKeys.contains(key)) {
                remove.add(key);
            }
        }
        for (String prefix : donePrefixes) {
            boolean storedLeft = false;
            for (String key : keys) {
                if (key.startsWith(prefix + UNTITLED_KEY_PREFIX) && !remove.contains(key)) {
                    storedLeft = true;
                    break;
                }
            }
            if (!storedLeft) {
                remove.add(prefix + UNREADABLE_NAME);
                remove.add(prefix + UNREADABLE_ACTIVE);
            }
        }
        return remove;
    }

    /**
     * Rules put back together from a list's chunks when its manifest is gone: every generation whose chunks are
     * numbered 0..N-1 without gaps and read as rules. Generation numbers are reused from save to save, so they don't
     * tell which version is the latest.
     * @return readable generations by generation number
     * @throws IllegalStateException if there are no chunks, or none of the generations can be read
     */
    static Map<Integer, AddressFilterList> reassembleChunks(Preferences node, String key) throws BackingStoreException {
        String prefix = key + ".";
        Map<Integer, Map<Integer, String>> generations = new TreeMap<>();
        for (String storedKey : node.keys()) {
            if (storedKey.startsWith(prefix)) {
                String[] parts = storedKey.substring(prefix.length()).split("\\.", -1);
                if (parts.length == 2 && parts[0].matches("\\d{1,9}") && parts[1].matches("\\d{1,9}")) {
                    generations.computeIfAbsent(Integer.parseInt(parts[0]), g -> new TreeMap<>())
                            .put(Integer.parseInt(parts[1]), node.get(storedKey, ""));
                }
            }
        }
        if (generations.isEmpty()) {
            throw new IllegalStateException("No stored rules under " + key);
        }
        Map<Integer, AddressFilterList> readable = new TreeMap<>();
        Exception lastError = null;
        for (Map.Entry<Integer, Map<Integer, String>> generation : generations.entrySet()) {
            Map<Integer, String> chunks = generation.getValue();
            StringBuilder rulesYaml = new StringBuilder();
            boolean complete = true;
            for (int i = 0; i < chunks.size(); i++) {
                String chunk = chunks.get(i);
                if (chunk == null) {
                    complete = false;
                    break;
                }
                rulesYaml.append(chunk);
            }
            if (!complete) {
                continue;
            }
            try {
                readable.put(generation.getKey(), parseRules(rulesYaml.toString()));
                LOGGER.warn("Reassembled generation {} of the rules under {} ({} chunks) without a manifest",
                        generation.getKey(), key, chunks.size());
            } catch (Exception e) {
                lastError = e;
            }
        }
        if (readable.isEmpty()) {
            throw new IllegalStateException("No complete readable generation of chunks under " + key
                    + (lastError == null ? "" : ": " + lastError.getMessage()));
        }
        return readable;
    }

    /** The {@value #UNREADABLE_PREFIX}N. prefix of a kept key, or null for other keys */
    static @Nullable String unreadablePrefixOf(String key) {
        if (!key.startsWith(UNREADABLE_PREFIX)) {
            return null;
        }
        int end = key.indexOf('.', UNREADABLE_PREFIX.length());
        return end < 0 ? null : key.substring(0, end + 1);
    }

    static boolean prefixInUse(String prefix, Set<String> keys) {
        for (String key : keys) {
            if (key.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Save lists in the given (tab) order. If an untitled list can't be saved (e.g. can't be serialized), its
     * previously saved version is kept; if there is none, the list is left out.
     * UI thread only.
     * @return error messages for anything that couldn't be saved; empty on success
     */
    static List<String> save(Preferences node, List<RuleListForm> ruleLists) {
        List<String> errors = new ArrayList<>();
        try {
            Set<String> existingKeys = Set.of(node.keys());
            // Keys owned by open lists, plus keys still in the node, are not handed out to new lists
            Set<String> takenKeys = new HashSet<>();
            for (String existingKey : existingKeys) {
                takenKeys.add(listKeyOf(existingKey));
            }
            for (RuleListForm ruleList : ruleLists) {
                if (ruleList.getFile() == null && ruleList.preferencesKey != null) {
                    takenKeys.add(ruleList.preferencesKey);
                }
            }

            List<Entry> entries = new ArrayList<>();
            Map<String, String> values = new LinkedHashMap<>();
            /* Recovered lists saved now: their kept copies can go */
            List<RuleListForm> recoveredSaved = new ArrayList<>();
            Set<String> keptKeys = new HashSet<>();
            int nextKeyNumber = 0;

            // Prepare and validate everything before writing, so a failure never leaves the index and lists inconsistent
            for (RuleListForm ruleList : ruleLists) {
                boolean active = ruleList.activeProperty().get();
                File file = ruleList.getFile();
                if (file != null) {
                    ruleList.preferencesKey = null;
                    entries.add(new Entry(EntryType.FILE, file.getPath(), null, null, active));
                    continue;
                }

                String error = null;
                String rulesYaml = null;
                try {
                    rulesYaml = YAML_MAPPER.writeValueAsString(ruleList.getRules());
                } catch (Exception e) {
                    LOGGER.error("Can't serialize rule list \"{}\"", ruleList.getListName(), e);
                    error = "can't be serialized: " + e;
                }

                String key = ruleList.preferencesKey;
                if (error == null) {
                    if (key == null) {
                        while (takenKeys.contains(UNTITLED_KEY_PREFIX + nextKeyNumber)) {
                            nextKeyNumber++;
                        }
                        key = UNTITLED_KEY_PREFIX + nextKeyNumber;
                        takenKeys.add(key);
                        ruleList.preferencesKey = key;
                    }
                    values.putAll(storedValues(key, checkNotNull(rulesYaml), existingKeys));
                    if (ruleList.recoveredFrom != null) {
                        recoveredSaved.add(ruleList);
                    }
                } else if (key != null && existingKeys.contains(key)) {
                    LOGGER.error("Rule list \"{}\" {}; keeping its previously saved version", ruleList.getListName(), error);
                    errors.add("\"" + ruleList.getListName() + "\" " + error + " - its previously saved version will be restored");
                    keptKeys.add(key);
                } else {
                    LOGGER.error("Rule list \"{}\" {}; no previously saved version to keep", ruleList.getListName(), error);
                    errors.add("\"" + ruleList.getListName() + "\" " + error + " - it will be lost");
                    continue;
                }
                entries.add(new Entry(EntryType.UNTITLED, null, key, ruleList.getListName(), active));
            }

            String indexYaml = YAML_MAPPER.writeValueAsString(new Index(entries));
            if (indexYaml.length() > Preferences.MAX_VALUE_LENGTH) {
                LOGGER.error("Rule lists index is too large to be kept in preferences: {} > {} chars",
                        indexYaml.length(), Preferences.MAX_VALUE_LENGTH);
                errors.add("List of open rule lists is too large (" + indexYaml.length()
                        + " of max " + Preferences.MAX_VALUE_LENGTH + " chars) - the previously saved state will be restored");
                return errors;
            }

            // Lists first, index next, cleanup last: an interruption may leave unused keys, but never a missing list
            values.forEach(node::put);
            node.put(INDEX_KEY, indexYaml);
            // A kept copy's recovered keys go once every open list recovered from it is saved (a copy can give several)
            Set<String> recoveredPrefixes = new HashSet<>();
            for (RuleListForm ruleList : recoveredSaved) {
                recoveredPrefixes.add(checkNotNull(ruleList.recoveredFrom));
            }
            for (RuleListForm ruleList : ruleLists) {
                if (ruleList.recoveredFrom != null && !recoveredSaved.contains(ruleList)) {
                    recoveredPrefixes.remove(ruleList.recoveredFrom);
                }
            }
            Set<String> usedKeys = new HashSet<>();
            for (RuleListForm ruleList : recoveredSaved) {
                if (recoveredPrefixes.contains(ruleList.recoveredFrom)) {
                    usedKeys.addAll(ruleList.recoveredKeys);
                }
            }
            Set<String> keptToRemove = keptKeysToRemove(Set.of(node.keys()), recoveredPrefixes, usedKeys);
            for (String key : node.keys()) {
                if (unreadablePrefixOf(key) != null) {
                    // Only what saved recovered lists were read from; anything else in the copy stays
                    if (keptToRemove.contains(key)) {
                        node.remove(key);
                    }
                } else if (!key.equals(INDEX_KEY) && !values.containsKey(key) && !keptKeys.contains(listKeyOf(key))) {
                    node.remove(key);
                }
            }
            node.flush();
            for (RuleListForm ruleList : recoveredSaved) {
                if (recoveredPrefixes.contains(ruleList.recoveredFrom)) {
                    ruleList.recoveredFrom = null;
                    ruleList.recoveredKeys = Set.of();
                }
            }
        } catch (Exception e) {
            LOGGER.error("Can't save rule lists to preferences", e);
            errors.add("Can't save rule lists to preferences: " + e);
        }
        return errors;
    }

    /**
     * The values to store a list's rules under its key: the rules themselves if they fit into one value, otherwise
     * chunks under a generation no existing key uses, followed by the manifest (in that order, so the manifest is
     * written last).
     */
    static Map<String, String> storedValues(String key, String rulesYaml, Set<String> existingKeys) {
        Map<String, String> values = new LinkedHashMap<>();
        if (rulesYaml.length() <= Preferences.MAX_VALUE_LENGTH && !rulesYaml.startsWith(CHUNKED_MARKER)) {
            values.put(key, rulesYaml);
            return values;
        }
        int generation = 0;
        while (generationInUse(key, generation, existingKeys)) {
            generation++;
        }
        List<String> chunks = split(rulesYaml);
        for (int i = 0; i < chunks.size(); i++) {
            values.put(chunkKey(key, generation, i), chunks.get(i));
        }
        values.put(key, CHUNKED_MARKER + "generation=" + generation + " chunks=" + chunks.size());
        return values;
    }

    /**
     * The stored rules of a list, put back together if chunked; null if the key has no value.
     * @throws IllegalStateException if the manifest is malformed or a chunk is missing
     */
    static @Nullable String readRules(Preferences node, String key) {
        String value = node.get(key, null);
        if (value == null || !value.startsWith(CHUNKED_MARKER)) {
            return value;
        }
        Matcher manifest = MANIFEST.matcher(value.trim());
        if (!manifest.matches()) {
            throw new IllegalStateException("Malformed chunk manifest under " + key + ": " + value);
        }
        int generation = Integer.parseInt(manifest.group(1));
        int chunks = Integer.parseInt(manifest.group(2));
        if (chunks > MAX_CHUNKS) {
            throw new IllegalStateException("Implausible chunk count under " + key + ": " + chunks);
        }
        StringBuilder rules = new StringBuilder();
        for (int i = 0; i < chunks; i++) {
            String chunk = node.get(chunkKey(key, generation, i), null);
            if (chunk == null) {
                throw new IllegalStateException("Chunk " + i + " of " + chunks + " missing under " + key);
            }
            rules.append(chunk);
        }
        return rules.toString();
    }

    /** Splits into values of at most {@link #CHUNK_LENGTH} chars, never between the two chars of a surrogate pair */
    static List<String> split(String text) {
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + CHUNK_LENGTH, text.length());
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            chunks.add(text.substring(start, end));
            start = end;
        }
        return chunks;
    }

    static String chunkKey(String key, int generation, int index) {
        return key + "." + generation + "." + index;
    }

    static boolean generationInUse(String key, int generation, Set<String> existingKeys) {
        String prefix = key + "." + generation + ".";
        for (String existing : existingKeys) {
            if (existing.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** The list key a stored key belongs to: itself, or for a chunk ({@code untitled.N.G.I}) its list's key */
    static String listKeyOf(String key) {
        if (key.startsWith(UNTITLED_KEY_PREFIX)) {
            int end = key.indexOf('.', UNTITLED_KEY_PREFIX.length());
            if (end >= 0) {
                return key.substring(0, end);
            }
        }
        return key;
    }

    private RuleListsPreferences() {}
}
