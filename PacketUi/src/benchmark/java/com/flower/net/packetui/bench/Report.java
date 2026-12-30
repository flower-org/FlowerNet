package com.flower.net.packetui.bench;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Medians across repetitions, the summary table and the comparison with a baseline. */
final class Report {
    private Report() { }

    /**
     * A reported metric: where it is in a run's result, and whether lower is better. A run where the metric is
     * missing (e.g. no recovery within the cap) doesn't count towards its median; see {@code incomplete}.
     */
    record Metric(String key, String title, String path, boolean lowerIsBetter) { }

    static final List<Metric> METRICS = List.of(
            new Metric("pps", "Achieved pps", "traffic.achievedPps", false),
            new Metric("latP50", "Decision p50 ms", "decisionLatencyMs.p50", true),
            new Metric("latP95", "Decision p95 ms", "decisionLatencyMs.p95", true),
            new Metric("latP99", "Decision p99 ms", "decisionLatencyMs.p99", true),
            new Metric("latMax", "Decision max ms", "decisionLatencyMs.max", true),
            new Metric("fxP99", "FX wait p99 ms", "fxQueue.waitDuringTrafficMs.p99", true),
            new Metric("fxMax", "FX wait max ms", "fxQueue.waitDuringTrafficMs.max", true),
            new Metric("recovery", "FX recovery ms", "fxQueue.recoveryMs", true),
            new Metric("cpu", "Process cores", "cpu.processCoresDuringTraffic", true),
            new Metric("fxCpu", "FX thread core", "cpu.fxCoreDuringTraffic", true),
            new Metric("deciderCpu", "Decider core", "cpu.deciderCoreDuringTraffic", true),
            new Metric("jvmCpu", "GC+JIT cores", "cpu.jvmInternalCoresDuringTraffic", true),
            new Metric("alloc", "Alloc MB/s", "memory.allocationMBPerSecond", true),
            new Metric("allocPerPacket", "Alloc B/packet", "memory.allocationBytesPerPacket", true),
            new Metric("allocTotalPerPacket", "Alloc B/packet incl. recovery",
                    "memory.allocationThroughRecoveryBytesPerPacket", true),
            new Metric("barrier", "FX queue barrier ms", "fxQueue.queueBarrierMs", true),
            new Metric("peakHeap", "Peak heap MB", "memory.peakHeapMB", true),
            new Metric("retained", "Retained heap MB", "memory.retainedHeapAfterRunMB", true),
            new Metric("gcPauses", "GC pauses", "gc.pauses", true),
            new Metric("gcMax", "GC max pause ms", "gc.maxPauseMs", true),
            new Metric("fullGcs", "Full GCs", "gc.fullGcs", true));

    /** The columns of the summary table, a subset of {@link #METRICS}. */
    static final List<String> SUMMARY = List.of("pps", "latP50", "latP99", "latMax", "fxP99", "fxMax", "recovery",
            "fxCpu", "deciderCpu", "allocTotalPerPacket", "peakHeap", "retained", "gcMax");

    static JsonNode at(JsonNode node, String path) {
        for (String part : path.split("\\.", -1)) {
            node = node.path(part);
        }
        return node;
    }

    /** Per scenario, in first-run order: each metric's median, plus how many runs had errors or problems. */
    static ObjectNode medians(ArrayNode runs) {
        Map<String, List<JsonNode>> byScenario = new LinkedHashMap<>();
        for (JsonNode run : runs) {
            byScenario.computeIfAbsent(run.path("scenario").asText(), k -> new ArrayList<>()).add(run);
        }
        ObjectNode medians = PacketUiBenchmark.JSON.createObjectNode();
        for (Map.Entry<String, List<JsonNode>> entry : byScenario.entrySet()) {
            ObjectNode node = medians.putObject(entry.getKey());
            List<JsonNode> scenarioRuns = entry.getValue();
            int errors = 0;
            int notRecovered = 0;
            int inaccurate = 0;
            for (JsonNode run : scenarioRuns) {
                if (run.has("error")) {
                    errors++;
                } else if (!run.path("fxQueue").path("recovered").asBoolean()) {
                    notRecovered++;
                } else if (!run.path("accuracy").path("ok").asBoolean()) {
                    inaccurate++;
                }
            }
            node.put("runs", scenarioRuns.size());
            node.put("errors", errors);
            node.put("notRecovered", notRecovered);
            node.put("inaccurate", inaccurate);
            for (Metric metric : METRICS) {
                double[] values = scenarioRuns.stream()
                        .map(run -> at(run, metric.path()))
                        .filter(JsonNode::isNumber)
                        .mapToDouble(JsonNode::asDouble)
                        .toArray();
                if (values.length > 0) {
                    node.put(metric.key(), median(values));
                }
            }
        }
        return medians;
    }

    static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int n = sorted.length;
        return n % 2 == 1 ? sorted[n / 2] : (sorted[n / 2 - 1] + sorted[n / 2]) / 2;
    }

    static Metric metric(String key) {
        return METRICS.stream().filter(m -> m.key().equals(key)).findFirst().orElseThrow();
    }

    static String summary(JsonNode results) {
        JsonNode meta = results.path("meta");
        StringBuilder out = new StringBuilder();
        out.append("# PacketUi benchmark")
                .append(meta.path("label").asText().isBlank() ? "" : ": " + meta.path("label").asText())
                .append("\n\n");
        out.append("Commit ").append(meta.path("commit").asText("?"));
        JsonNode changes = meta.path("workingTreeChanges");
        out.append(changes.isArray() && changes.size() > 0 ? " plus " + changes.size() + " changed files" : "")
                .append(", ").append(meta.path("java").asText()).append(", ").append(meta.path("cores").asInt())
                .append(" cores, load average at start ").append(meta.path("loadAverageAtStart").asText())
                .append(", ").append(meta.path("repeat").asInt()).append(" runs per scenario (medians).\n\n");

        out.append("| Scenario |");
        for (String key : SUMMARY) {
            out.append(' ').append(metric(key).title()).append(" |");
        }
        out.append(" Accuracy |\n|---|");
        out.append("---:|".repeat(SUMMARY.size())).append("---|\n");
        JsonNode medians = results.path("medians");
        medians.fieldNames().forEachRemaining(name -> {
            JsonNode m = medians.path(name);
            out.append("| ").append(name).append(" |");
            for (String key : SUMMARY) {
                out.append(' ').append(format(m.path(key))).append(" |");
            }
            out.append(' ').append(status(m)).append(" |\n");
        });
        out.append("""

                FX wait: how long work posted to the JavaFX thread waited during the traffic (a probe every 10 ms).
                FX recovery: once the last packet was answered, how long until the UI showed all of it and the JavaFX
                queue had drained. Alloc B/packet incl. recovery: everything but the load generator allocated, through
                recovery, per packet.
                FX thread / decider core: share of one core. Heap figures leave out the benchmark's own arrays.
                Retained heap: after a full GC once the queue drained. Full definitions: PacketUi/benchmark/README.md.
                """);
        return out.toString();
    }

    static String status(JsonNode m) {
        List<String> notes = new ArrayList<>();
        if (m.path("errors").asInt() > 0) {
            notes.add(m.path("errors").asInt() + " errors");
        }
        if (m.path("notRecovered").asInt() > 0) {
            notes.add(m.path("notRecovered").asInt() + " not drained");
        }
        if (m.path("inaccurate").asInt() > 0) {
            notes.add(m.path("inaccurate").asInt() + " inaccurate");
        }
        return notes.isEmpty() ? "ok" : String.join(", ", notes) + " of " + m.path("runs").asInt();
    }

    static String format(JsonNode value) {
        if (!value.isNumber()) {
            return "—";
        }
        double v = value.asDouble();
        if (Math.abs(v) >= 100) {
            return String.format(Locale.ROOT, "%,.0f", v);
        }
        if (Math.abs(v) >= 1) {
            return String.format(Locale.ROOT, "%.1f", v);
        }
        return String.format(Locale.ROOT, "%.3f", v);
    }

    /** Medians of {@code current} against {@code baseline}, per scenario both have. */
    static String comparison(JsonNode baseline, JsonNode current) {
        StringBuilder out = new StringBuilder();
        out.append("# Comparison\n\nBaseline: ").append(describe(baseline)).append("\nCurrent: ")
                .append(describe(current)).append("\n\n");
        out.append("Change is current against baseline; **bold** marks a change of 10% or more for the better, "
                + "_italics_ 10% or more for the worse. Single runs vary; check `runs` in results.json before "
                + "reading much into a small change.\n");
        JsonNode baseMedians = baseline.path("medians");
        JsonNode currentMedians = current.path("medians");
        currentMedians.fieldNames().forEachRemaining(name -> {
            if (!baseMedians.has(name)) {
                return;
            }
            JsonNode b = baseMedians.path(name);
            JsonNode c = currentMedians.path(name);
            out.append("\n## ").append(name).append("\n\n| Metric | Baseline | Current | Change |\n|---|---:|---:|---:|\n");
            for (Metric metric : METRICS) {
                JsonNode bv = b.path(metric.key());
                JsonNode cv = c.path(metric.key());
                out.append("| ").append(metric.title()).append(" | ").append(format(bv)).append(" | ")
                        .append(format(cv)).append(" | ").append(change(metric, bv, cv)).append(" |\n");
            }
            out.append("| Status | ").append(status(b)).append(" | ").append(status(c)).append(" | |\n");
        });
        return out.toString();
    }

    static String describe(JsonNode results) {
        JsonNode meta = results.path("meta");
        return (meta.path("label").asText().isBlank() ? "" : meta.path("label").asText() + ", ")
                + "commit " + meta.path("commit").asText("?") + ", started " + meta.path("started").asText();
    }

    static String change(Metric metric, JsonNode before, JsonNode after) {
        if (!before.isNumber() || !after.isNumber()) {
            return before.isNumber() == after.isNumber() ? "" : "n/a";
        }
        double b = before.asDouble();
        double a = after.asDouble();
        if (b == 0) {
            return a == 0 ? "0%" : "new";
        }
        double percent = (a - b) / Math.abs(b) * 100;
        String text = String.format(Locale.ROOT, "%+.0f%%", percent);
        boolean better = metric.lowerIsBetter() ? percent < 0 : percent > 0;
        if (Math.abs(percent) >= 10) {
            return better ? "**" + text + "**" : "_" + text + "_";
        }
        return text;
    }
}
