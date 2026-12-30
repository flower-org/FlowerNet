package com.flower.net.packetui.bench;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.flower.net.dns.dotclient.ResolvedHosts;
import com.flower.net.packetui.server.ConnectionFilterDecider;
import com.flower.net.packetui.server.DeciderServer;
import com.flower.net.packetui.server.Subnets;
import com.flower.net.ruler.forms.traffic.BenchmarkAccess;
import com.flower.net.ruler.forms.traffic.TrafficControlForm;
import com.flower.net.ruler.interfaces.ConnectionsTextSetter;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;

import javax.annotation.Nullable;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.prefs.Preferences;

/**
 * Runs one scenario in this JVM and writes its result.json. Started by {@link PacketUiBenchmark}, one JVM per run,
 * so no run inherits another's heap, JIT state or JavaFX queue.
 *
 * <p>The production pieces run unchanged: nfbridge's socket protocol into {@link DeciderServer}, the packet
 * decision in {@link ConnectionFilterDecider}, and {@link TrafficControlForm} with its capture tabs, in a shown
 * window, with a {@link ResolvedHosts} as the DNS server would fill it. Settings live in a Preferences node of the
 * run's own, removed at the end; the running PacketUi's settings are never read or written.
 */
public final class BenchmarkRun {
    static final String PREFS_ROOT = "com/flower/net/packetui/benchmark";
    static final String INTERNAL_SUBNETS = "192.168.0.0/16";
    /** Warm-up traffic goes to destinations of its own, far from the scenario's, so the run starts with them unseen */
    static final int WARMUP_DESTINATION_OFFSET = 2_000_000;
    static final int WARMUP_POOL = 50;
    static final long WARMUP_MILLIS = 5_000;
    /** When, into the measured traffic, the top row of each capture table is selected (as a user watching might) */
    static final long SELECT_AFTER_MILLIS = 1_000;
    /** After the queue drains: lets the 1 s debounced rule-list save run, so it's counted in the run */
    static final long SETTLE_MILLIS = 1_500;

    private BenchmarkRun() { }

    public static void main(String[] args) throws Exception {
        String scenarioName = null;
        Path runDir = null;
        List<String> rest = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--scenario" -> scenarioName = args[++i];
                case "--run-dir" -> runDir = Path.of(args[++i]);
                default -> rest.add(args[i]);
            }
        }
        if (scenarioName == null || runDir == null) {
            throw new IllegalArgumentException("--scenario and --run-dir are required");
        }
        Scenario scenario = Scenario.all().get(scenarioName);
        if (scenario == null) {
            throw new IllegalArgumentException("Unknown scenario " + scenarioName);
        }
        Options options = Options.parse(rest.toArray(new String[0]));
        Files.createDirectories(runDir);

        Map<String, Object> result;
        int exit = 0;
        try {
            result = new BenchmarkRun.Runner(scenario, options).run();
        } catch (Throwable e) {
            e.printStackTrace();
            result = new LinkedHashMap<>();
            result.put("scenario", scenario.name());
            result.put("error", e.toString());
            exit = 1;
        }
        ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        json.writeValue(runDir.resolve("result.json").toFile(), result);
        System.out.flush();
        // JavaFX and Netty threads would keep the JVM alive
        Runtime.getRuntime().halt(exit);
    }

    static final class Runner {
        final Scenario scenario;
        final Options options;
        final Map<String, Object> result = new LinkedHashMap<>();
        final List<String> problems = new ArrayList<>();

        TrafficControlForm form;
        Label countersLabel;
        /** Rows selected during the traffic, to check that selection follows them through updates and re-sorts */
        volatile @Nullable Object statsSelected;
        volatile @Nullable Object rawSelected;
        Stage stage;

        Runner(Scenario scenario, Options options) {
            this.scenario = scenario;
            this.options = options;
        }

        Map<String, Object> run() throws Exception {
            result.put("scenario", scenario.name());
            result.put("description", scenario.description());
            result.put("traffic", scenario.traffic().name().toLowerCase());
            result.put("segments", scenario.segments(options));
            result.put("destinations", scenario.unique() ? "unique" : Integer.toString(scenario.pool()));

            Preferences prefs = Preferences.userRoot().node(PREFS_ROOT + "/run-" + ProcessHandle.current().pid());
            Path socketDir = Files.createTempDirectory("pkbench");
            Path socket = socketDir.resolve("decider.sock");
            DeciderServer server = null;
            try {
                startUi(prefs);

                ResolvedHosts resolvedHosts = new ResolvedHosts();
                if (scenario.resolved()) {
                    for (int i = 0; i < scenario.pool(); i++) {
                        resolvedHosts.record("h" + i + ".bench.example",
                                List.of(InetAddress.getByName(LoadGenerator.destinationHost(i))));
                    }
                }
                ConnectionFilterDecider decider = new ConnectionFilterDecider();
                decider.addConnectionFilter(form);
                decider.setInternalSubnets(Subnets.parse(INTERNAL_SUBNETS));
                decider.setResolvedHosts(resolvedHosts);
                server = new DeciderServer(decider);
                server.start(socket);

                measure(socket);
            } finally {
                if (server != null) {
                    server.stop();
                }
                Files.deleteIfExists(socket);
                Files.deleteIfExists(socketDir);
                try {
                    prefs.removeNode();
                    Preferences.userRoot().node(PREFS_ROOT).flush();
                } catch (Exception e) {
                    problems.add("could not remove the benchmark's preferences node: " + e);
                }
            }
            result.put("problems", problems);
            return result;
        }

        void startUi(Preferences prefs) throws Exception {
            CompletableFuture<Void> started = new CompletableFuture<>();
            Platform.startup(() -> started.complete(null));
            started.get(30, TimeUnit.SECONDS);
            Platform.setImplicitExit(false);
            fx(() -> {
                countersLabel = new Label();
                ConnectionsTextSetter mainForm = new ConnectionsTextSetter() {
                    @Override
                    public void setConnectionsText(String text) {
                        countersLabel.setText(text);
                    }

                    @Override
                    public String countersTitle() {
                        return "Packets";
                    }
                };
                form = new TrafficControlForm(mainForm, prefs);
                BorderPane root = new BorderPane(form);
                root.setBottom(countersLabel);
                stage = new Stage();
                stage.setTitle("PacketUi benchmark: " + scenario.name());
                stage.setScene(new Scene(root, 1024, 768));
                stage.setX(0);
                stage.setY(0);
                form.setStage(stage);
                BenchmarkAccess.configure(form, new BenchmarkAccess.Settings(
                        BenchmarkAccess.MODE_ALLOW, true,
                        scenario.autoAdd() ? BenchmarkAccess.AUTO_ADD_ALLOW : BenchmarkAccess.AUTO_ADD_NONE,
                        scenario.capture().stats, scenario.captureLimit(),
                        scenario.capture().raw, scenario.captureLimit()));
                // The tab a user watching would have open: Raw Capture only when it's the one capturing
                BenchmarkAccess.showCaptureTab(form, scenario.capture() == Scenario.Capture.RAW);
                if (options.show) {
                    stage.show();
                }
                return null;
            }, 30_000);
            result.put("windowShown", options.show);
            result.put("uiUpdateIntervalMs", System.getProperty("flower.ui.updateIntervalMs", "default"));
        }

        void measure(Path socket) throws Exception {
            // Warm-up: same settings, destinations of its own, not measured
            double warmupRate = Math.min(scenario.rate(options), options.sustainedRate);
            LoadGenerator warmup = new LoadGenerator(socket,
                    List.of(new Scenario.Segment(warmupRate, WARMUP_MILLIS)), WARMUP_POOL, options.window,
                    WARMUP_DESTINATION_OFFSET);
            warmup.run();
            if (FxQueueProbe.drain(options.recoveryCapMillis) < 0) {
                problems.add("JavaFX queue did not drain after the warm-up");
            }
            Thread.sleep(SETTLE_MILLIS);
            BenchmarkAccess.Counters before = fx(() -> {
                BenchmarkAccess.clearCaptures(form);
                return BenchmarkAccess.counters(form);
            }, 30_000);
            int rulesBefore = fx(() -> BenchmarkAccess.targetListAddressRules(form), 30_000);

            JvmMeter meter = new JvmMeter();
            FxQueueProbe probe = new FxQueueProbe();
            LoadGenerator load = new LoadGenerator(socket, scenario.segments(options), scenario.pool(),
                    options.window, 0);
            long overhead = load.arrayBytes() + probe.arrayBytes();
            meter.retainedHeap();
            long heapAtStart = meter.heapUsed();
            meter.resetPeak();
            int pausesBefore = meter.pauses().size();
            JvmMeter.ThreadSnapshot threadsBefore = meter.threadSnapshot();
            long cpuBefore = meter.processCpuNanos();
            probe.start();
            long start = System.nanoTime();
            Thread selector = new Thread(() -> {
                try {
                    Thread.sleep(SELECT_AFTER_MILLIS);
                } catch (InterruptedException e) {
                    return;
                }
                Platform.runLater(() -> {
                    if (scenario.capture().stats) {
                        statsSelected = BenchmarkAccess.selectTopRow(form, true);
                    }
                    if (scenario.capture().raw) {
                        rawSelected = BenchmarkAccess.selectTopRow(form, false);
                    }
                });
            }, "bench-select");
            selector.setDaemon(true);
            selector.start();

            load.run();

            long trafficEnd = load.lastAnswerNanos;
            JvmMeter.ThreadSnapshot threadsAtEnd = meter.threadSnapshot();
            long cpuAtEnd = meter.processCpuNanos();
            long heapAtEnd = meter.heapUsed();
            long peakDuringTraffic = meter.peakHeapUsed();

            // Recovery, two ways. The queue barrier: a task posted now has run, so everything queued before it has.
            // UI completion: the UI shows every packet (counters, capture tables, auto-added rules). With batched
            // updates the barrier can pass while a batch is still pending, so recovery is when both are true.
            long deadline = trafficEnd + options.recoveryCapMillis * 1_000_000L;
            long barrier = FxQueueProbe.drain(options.recoveryCapMillis);
            long barrierAt = barrier >= 0 ? System.nanoTime() : -1;
            Completion completion = barrier >= 0
                    ? awaitCompletion(load, before, rulesBefore, deadline)
                    : new Completion(false, -1, List.of("the queue barrier did not pass within the cap"), 0);
            long finalBarrier = completion.complete()
                    ? FxQueueProbe.drain(Math.max(1, (deadline - System.nanoTime()) / 1_000_000L)) : -1;
            boolean recoveredInTime = completion.complete() && finalBarrier >= 0;
            long recovered = System.nanoTime();
            probe.stop();
            JvmMeter.ThreadSnapshot threadsAfter = meter.threadSnapshot();
            long cpuAfter = meter.processCpuNanos();
            if (recoveredInTime) {
                // The debounced rule-list save, and anything else it sets off
                Thread.sleep(SETTLE_MILLIS);
                if (FxQueueProbe.drain(options.recoveryCapMillis) < 0) {
                    problems.add("JavaFX queue did not drain after the settle time");
                }
            }
            long peakHeap = meter.peakHeapUsed();
            List<JvmMeter.Pause> pauses = meter.pauses().subList(pausesBefore, meter.pauses().size());

            // ---- traffic ----
            double trafficSeconds = (trafficEnd - start) / 1e9;
            int answered = load.answered;
            Map<String, Object> traffic = new LinkedHashMap<>();
            traffic.put("packets", answered);
            traffic.put("seconds", round(trafficSeconds, 3));
            traffic.put("achievedPps", round(answered / trafficSeconds, 1));
            traffic.put("offeredPps", offeredPps());
            traffic.put("notAllowed", load.notAllowed);
            traffic.put("capacityReached", load.capacityReached);
            result.put("traffic", traffic);

            long[] latencies = Arrays.copyOf(load.times, answered);
            result.put("decisionLatencyMs", percentiles(latencies));

            // ---- JavaFX queue ----
            Map<String, Object> fxQueue = new LinkedHashMap<>();
            fxQueue.put("waitDuringTrafficMs", percentiles(probe.waitsBetween(start, trafficEnd, recovered)));
            fxQueue.put("recoveryMs", recoveredInTime ? round((recovered - trafficEnd) / 1e6, 1) : null);
            fxQueue.put("recovered", recoveredInTime);
            fxQueue.put("queueBarrierMs", barrier >= 0 ? round((barrierAt - trafficEnd) / 1e6, 1) : null);
            fxQueue.put("uiCompleteMs", completion.complete()
                    ? round((completion.at() - trafficEnd) / 1e6, 1) : null);
            fxQueue.put("uiIncomplete", completion.missing());
            fxQueue.put("uiChecks", completion.checks());
            fxQueue.put("recoveryCapMs", options.recoveryCapMillis);
            result.put("fxQueue", fxQueue);

            // ---- CPU ----
            Map<String, Object> cpu = new LinkedHashMap<>();
            long processCpu = cpuAtEnd - cpuBefore;
            cpu.put("processCoresDuringTraffic", round(processCpu / 1e9 / trafficSeconds, 3));
            long javaThreadsCpu = 0;
            for (String group : List.of("fx", "decider", "render", "benchmark", "other")) {
                long groupCpu = JvmMeter.delta(threadsAtEnd.cpuNanos(), threadsBefore.cpuNanos(), group);
                javaThreadsCpu += groupCpu;
                cpu.put(group + "CoreDuringTraffic", round(groupCpu / 1e9 / trafficSeconds, 3));
            }
            // GC workers and the JIT compiler aren't Java threads: the rest of the process time is theirs
            cpu.put("jvmInternalCoresDuringTraffic", round((processCpu - javaThreadsCpu) / 1e9 / trafficSeconds, 3));
            cpu.put("fxCpuSecondsAfterTraffic", round(JvmMeter.delta(threadsAfter.cpuNanos(),
                    threadsAtEnd.cpuNanos(), "fx") / 1e9, 3));
            cpu.put("processCpuSecondsAfterTraffic", round((cpuAfter - cpuAtEnd) / 1e9, 3));
            cpu.put("availableCores", Runtime.getRuntime().availableProcessors());
            result.put("cpu", cpu);

            // ---- memory ----
            Map<String, Object> memory = new LinkedHashMap<>();
            long benchAllocated = JvmMeter.delta(threadsAtEnd.allocatedBytes(), threadsBefore.allocatedBytes(),
                    "benchmark");
            long appAllocated = threadsAtEnd.totalAllocated() - threadsBefore.totalAllocated() - benchAllocated;
            // During the traffic only, and through recovery: the JavaFX work the traffic left queued is the latter's
            long benchAllocatedTotal = JvmMeter.delta(threadsAfter.allocatedBytes(), threadsBefore.allocatedBytes(),
                    "benchmark");
            long appAllocatedTotal = threadsAfter.totalAllocated() - threadsBefore.totalAllocated()
                    - benchAllocatedTotal;
            memory.put("allocationMBPerSecond", round(appAllocated / 1e6 / trafficSeconds, 2));
            memory.put("allocationBytesPerPacket", answered == 0 ? null : appAllocated / answered);
            memory.put("allocationThroughRecoveryMB", round(appAllocatedTotal / 1e6, 2));
            memory.put("allocationThroughRecoveryBytesPerPacket",
                    answered == 0 ? null : appAllocatedTotal / answered);
            memory.put("throughRecoveryComplete", recoveredInTime);
            memory.put("fxAllocationMB", round(JvmMeter.delta(threadsAtEnd.allocatedBytes(),
                    threadsBefore.allocatedBytes(), "fx") / 1e6, 2));
            memory.put("fxAllocationThroughRecoveryMB", round(JvmMeter.delta(threadsAfter.allocatedBytes(),
                    threadsBefore.allocatedBytes(), "fx") / 1e6, 2));
            memory.put("deciderAllocationMB", round(JvmMeter.delta(threadsAtEnd.allocatedBytes(),
                    threadsBefore.allocatedBytes(), "decider") / 1e6, 2));
            memory.put("heapAtStartMB", mb(heapAtStart - overhead));
            memory.put("heapAtTrafficEndMB", mb(heapAtEnd - overhead));
            memory.put("peakHeapDuringTrafficMB", mb(peakDuringTraffic - overhead));
            memory.put("peakHeapMB", mb(peakHeap - overhead));
            memory.put("benchmarkArraysMB", mb(overhead));
            meter.stop();
            memory.put("retainedHeapAfterRunMB", recoveredInTime ? mb(meter.retainedHeap() - overhead) : null);
            memory.put("heapCommittedMB", mb(meter.heapCommitted()));
            memory.put("maxHeapMB", mb(Runtime.getRuntime().maxMemory()));
            result.put("memory", memory);

            // ---- GC ----
            Map<String, Object> gc = new LinkedHashMap<>();
            long total = 0;
            long max = 0;
            int full = 0;
            List<Map<String, Object>> list = new ArrayList<>();
            for (JvmMeter.Pause pause : pauses) {
                total += pause.millis();
                max = Math.max(max, pause.millis());
                if (pause.action().contains("major")) {
                    full++;
                }
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("collector", pause.collector());
                p.put("action", pause.action());
                p.put("cause", pause.cause());
                p.put("ms", pause.millis());
                list.add(p);
            }
            gc.put("pauses", pauses.size());
            gc.put("fullGcs", full);
            gc.put("totalPauseMs", total);
            gc.put("maxPauseMs", max);
            gc.put("list", list.size() <= 50 ? list : list.subList(list.size() - 50, list.size()));
            result.put("gc", gc);

            // ---- accuracy ----
            result.put("accuracy", recoveredInTime
                    ? accuracy(load, before, rulesBefore)
                    : Map.of("checked", false, "reason", "the JavaFX queue did not drain within the cap"));
        }

        /** Whether the UI showed every packet, when that was first seen, and what was still missing if not. */
        record Completion(boolean complete, long at, List<String> missing, int checks) { }

        /**
         * Checks, on the JavaFX thread, until the UI shows all of the traffic or the deadline passes. One check is
         * queued at a time, so a busy JavaFX thread isn't given more work than it would get from a user.
         */
        Completion awaitCompletion(LoadGenerator load, BenchmarkAccess.Counters before, int rulesBefore,
                                   long deadline) throws Exception {
            List<String> missing = List.of("not checked");
            int checks = 0;
            while (true) {
                long left = (deadline - System.nanoTime()) / 1_000_000L;
                if (left <= 0) {
                    return new Completion(false, -1, missing, checks);
                }
                CompletableFuture<Map.Entry<Long, List<String>>> check = new CompletableFuture<>();
                Platform.runLater(() -> {
                    try {
                        check.complete(Map.entry(System.nanoTime(), incomplete(load, before, rulesBefore)));
                    } catch (Throwable e) {
                        check.completeExceptionally(e);
                    }
                });
                Map.Entry<Long, List<String>> result;
                try {
                    result = check.get(left, TimeUnit.MILLISECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    return new Completion(false, -1, List.of("the JavaFX thread did not get to the check"), checks);
                }
                checks++;
                missing = result.getValue();
                if (missing.isEmpty()) {
                    return new Completion(true, result.getKey(), List.of(), checks);
                }
                Thread.sleep(10);
            }
        }

        /** UI thread. What the UI doesn't show yet of the traffic; empty once it shows all of it. */
        List<String> incomplete(LoadGenerator load, BenchmarkAccess.Counters before, int rulesBefore) {
            List<String> missing = new ArrayList<>();
            int sent = load.answered;
            long expectedTotal = before.total() + sent;
            String label = countersLabel.getText();
            if (label == null || !label.contains("total: " + expectedTotal + " ")) {
                missing.add("counter label");
            }
            String lastHost = sent == 0 ? null : hostOf(LoadGenerator.destinationOf(sent - 1, scenario.pool()));
            int limit = scenario.captureLimit();
            if (scenario.capture().raw && sent > 0) {
                List<BenchmarkAccess.RawRow> rows = BenchmarkAccess.rawRows(form);
                if (rows.size() != Math.min(limit, sent) || !rows.get(rows.size() - 1).host().equals(lastHost)) {
                    missing.add("Raw Capture");
                }
            }
            if (scenario.capture().stats && sent > 0) {
                int distinct = load.destinationsSeen.cardinality();
                List<BenchmarkAccess.StatsRow> rows = BenchmarkAccess.statsRows(form);
                boolean hasLast = rows.stream().anyMatch(row -> row.host().equals(lastHost));
                long sum = rows.stream().mapToLong(BenchmarkAccess.StatsRow::count).sum();
                if (rows.size() != Math.min(limit, distinct) || !hasLast || (distinct <= limit && sum != sent)) {
                    missing.add("Capture Stats");
                }
            }
            if (scenario.autoAdd()
                    && BenchmarkAccess.targetListAddressRules(form) - rulesBefore != load.destinationsSeen.cardinality()) {
                missing.add("auto-added rules");
            }
            return missing;
        }

        double offeredPps() {
            long packets = 0;
            long millis = 0;
            for (Scenario.Segment segment : scenario.segments(options)) {
                if (Double.isInfinite(segment.pps())) {
                    return -1;
                }
                packets += Math.round(segment.pps() * segment.millis() / 1000.0);
                millis += segment.millis();
            }
            return round(packets * 1000.0 / millis, 1);
        }

        Map<String, Object> accuracy(LoadGenerator load, BenchmarkAccess.Counters before, int rulesBefore)
                throws Exception {
            Map<String, Object> accuracy = new LinkedHashMap<>();
            accuracy.put("checked", true);
            List<String> failures = new ArrayList<>();
            int sent = load.answered;
            BitSet seen = load.destinationsSeen;
            int distinct = seen.cardinality();

            BenchmarkAccess.Counters after = fx(() -> BenchmarkAccess.counters(form), 30_000);
            String label = fx(() -> countersLabel.getText(), 30_000);
            long total = after.total() - before.total();
            long allowed = after.allowed() - before.allowed();
            long prohibited = after.prohibited() - before.prohibited();
            accuracy.put("counterTotal", total);
            check(failures, "packet counter", sent, total);
            check(failures, "allowed counter", sent - load.notAllowed, allowed);
            check(failures, "prohibited counter", load.notAllowed, prohibited);
            String expectedLabel = String.format("Packets: total: %d allowed: %d prohibited: %d",
                    after.total(), after.allowed(), after.prohibited());
            if (!expectedLabel.equals(label)) {
                failures.add("counter label shows \"" + label + "\", counters are \"" + expectedLabel + "\"");
            }

            // Per destination, how many packets and when last
            Map<String, Integer> counts = new HashMap<>();
            for (int i = 0; i < sent; i++) {
                counts.merge(hostOf(LoadGenerator.destinationOf(i, scenario.pool())), 1, Integer::sum);
            }
            int limit = scenario.captureLimit();

            if (scenario.capture().stats) {
                List<BenchmarkAccess.StatsRow> rows = fx(() -> BenchmarkAccess.statsRows(form), 30_000);
                int expectedRows = Math.min(limit, distinct);
                accuracy.put("statsRows", rows.size());
                accuracy.put("statsRowsExpected", expectedRows);
                check(failures, "Capture Stats rows", expectedRows, rows.size());
                long sum = 0;
                int wrongCounts = 0;
                for (BenchmarkAccess.StatsRow row : rows) {
                    sum += row.count();
                    Integer expected = counts.get(row.host());
                    // Rows evicted and seen again restart from 1, so counts are exact only when nothing was evicted
                    if (expected == null || (distinct <= limit && row.count() != expected)
                            || row.count() > expected || row.port() != LoadGenerator.DESTINATION_PORT) {
                        wrongCounts++;
                    }
                }
                accuracy.put("statsCountSum", sum);
                accuracy.put("statsRowsWithWrongCount", wrongCounts);
                if (wrongCounts > 0) {
                    failures.add(wrongCounts + " Capture Stats rows have a wrong count or destination");
                }
                if (distinct <= limit) {
                    check(failures, "Capture Stats count total", sent, sum);
                }
                int outOfOrder = fx(() -> BenchmarkAccess.statsRowsOutOfOrder(form), 30_000);
                accuracy.put("statsRowsOutOfOrder", outOfOrder);
                if (outOfOrder > 0) {
                    failures.add(outOfOrder + " Capture Stats rows are out of the table's sort order");
                }
                String selection = fx(() -> BenchmarkAccess.selectionState(form, true, statsSelected), 30_000);
                accuracy.put("statsSelection", selection);
                if (selection.equals("lost")) {
                    failures.add("the selected Capture Stats row lost its selection");
                }
            }

            if (scenario.capture().raw) {
                List<BenchmarkAccess.RawRow> rows = fx(() -> BenchmarkAccess.rawRows(form), 30_000);
                int expectedRows = Math.min(limit, sent);
                accuracy.put("rawRows", rows.size());
                accuracy.put("rawRowsExpected", expectedRows);
                check(failures, "Raw Capture rows", expectedRows, rows.size());
                // The newest rows are the last packets, in order
                int mismatched = 0;
                for (int k = 0; k < rows.size() && k < sent; k++) {
                    int packet = sent - rows.size() + k;
                    if (!rows.get(k).host().equals(hostOf(LoadGenerator.destinationOf(packet, scenario.pool())))) {
                        mismatched++;
                    }
                }
                accuracy.put("rawRowsOutOfOrder", mismatched);
                if (mismatched > 0) {
                    failures.add(mismatched + " Raw Capture rows are not the last packets in order");
                }
                String selection = fx(() -> BenchmarkAccess.selectionState(form, false, rawSelected), 30_000);
                accuracy.put("rawSelection", selection);
                if (selection.equals("lost")) {
                    failures.add("the selected Raw Capture row lost its selection");
                }
            }

            if (scenario.autoAdd()) {
                int rules = fx(() -> BenchmarkAccess.targetListAddressRules(form), 30_000) - rulesBefore;
                accuracy.put("autoAddedRules", rules);
                check(failures, "auto-added rules", distinct, rules);
                // Rules must survive a restart: saved to preferences and read back
                BenchmarkAccess.Persisted persisted = fx(() -> BenchmarkAccess.persistAndReload(form), 60_000);
                accuracy.put("persistErrors", persisted.errors());
                accuracy.put("persistedRules", persisted.reloadedRules());
                if (!persisted.errors().isEmpty()) {
                    failures.add("saving rule lists failed: " + persisted.errors());
                }
                check(failures, "rules read back from preferences", persisted.savedRules(), persisted.reloadedRules());
            }

            accuracy.put("failures", failures);
            accuracy.put("ok", failures.isEmpty());
            return accuracy;
        }

        /** The host the decider sees for a destination: its resolved name, or the IP. */
        String hostOf(int destination) {
            return scenario.resolved() && destination < scenario.pool()
                    ? "h" + destination + ".bench.example"
                    : LoadGenerator.destinationHost(destination);
        }

        static void check(List<String> failures, String what, long expected, long actual) {
            if (expected != actual) {
                failures.add(what + ": expected " + expected + ", got " + actual);
            }
        }

        static <T> T fx(Callable<T> action, long timeoutMillis) throws Exception {
            CompletableFuture<T> future = new CompletableFuture<>();
            Platform.runLater(() -> {
                try {
                    future.complete(action.call());
                } catch (Throwable e) {
                    future.completeExceptionally(e);
                }
            });
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        }
    }

    static Map<String, Object> percentiles(long[] nanos) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", nanos.length);
        if (nanos.length == 0) {
            return result;
        }
        long[] sorted = nanos.clone();
        Arrays.sort(sorted);
        result.put("p50", round(at(sorted, 0.50) / 1e6, 3));
        result.put("p95", round(at(sorted, 0.95) / 1e6, 3));
        result.put("p99", round(at(sorted, 0.99) / 1e6, 3));
        result.put("max", round(sorted[sorted.length - 1] / 1e6, 3));
        return result;
    }

    private static long at(long[] sorted, double quantile) {
        int index = (int) Math.ceil(quantile * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, index))];
    }

    static double round(double value, int digits) {
        double scale = Math.pow(10, digits);
        return Math.round(value * scale) / scale;
    }

    static double mb(long bytes) {
        return round(bytes / 1048576.0, 1);
    }
}
