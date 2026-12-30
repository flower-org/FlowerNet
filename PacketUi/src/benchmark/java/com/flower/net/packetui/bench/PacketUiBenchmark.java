package com.flower.net.packetui.bench;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.prefs.Preferences;

/**
 * Runs the benchmark: each scenario in a JVM of its own ({@link BenchmarkRun}), {@code --repeat} times, round-robin so
 * slow drift on the machine spreads over all scenarios. Writes results.json (every run, plus medians), summary.md, and
 * with {@code --baseline} a comparison.md. See PacketUi/benchmark/README.md.
 */
public final class PacketUiBenchmark {
    static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private PacketUiBenchmark() { }

    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        Map<String, Scenario> all = Scenario.all();
        if (options.scenarios.contains("list")) {
            all.values().forEach(s -> System.out.printf("%-28s %s%n", s.name(), s.description()));
            return;
        }
        List<Scenario> scenarios = new ArrayList<>();
        for (String name : options.scenarios.isEmpty() ? all.keySet() : options.scenarios) {
            Scenario scenario = all.get(name);
            if (scenario == null) {
                throw new IllegalArgumentException("Unknown scenario " + name + "; --scenarios list shows them");
            }
            scenarios.add(scenario);
        }

        String stamp = LocalDateTime.now(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss"));
        Path dir = options.out.resolve(stamp + (options.label.isBlank() ? "" : "-" + options.label.replaceAll("\\W+", "_")));
        Files.createDirectories(dir);

        ObjectNode results = JSON.createObjectNode();
        results.set("meta", JSON.valueToTree(meta(options)));
        ArrayNode runs = results.putArray("runs");
        System.out.printf("PacketUi benchmark: %d scenarios x %d -> %s%n", scenarios.size(), options.repeat, dir);

        for (int rep = 1; rep <= options.repeat; rep++) {
            for (Scenario scenario : scenarios) {
                Path runDir = dir.resolve("runs").resolve(scenario.name() + "-r" + rep);
                JsonNode run = runScenario(scenario, options, runDir);
                ((ObjectNode) run).put("repetition", rep);
                runs.add(run);
                System.out.println("  " + oneLine(run));
                // Written as it goes, so an interrupted benchmark keeps what it measured
                JSON.writeValue(dir.resolve("results.json").toFile(), results);
            }
        }
        removeLeftoverPreferences();

        results.set("medians", Report.medians(runs));
        JSON.writeValue(dir.resolve("results.json").toFile(), results);
        Files.writeString(dir.resolve("summary.md"), Report.summary(results), StandardCharsets.UTF_8);
        System.out.println();
        System.out.println(Report.summary(results));
        if (options.baseline != null) {
            JsonNode baseline = JSON.readTree(options.baseline.toFile());
            String comparison = Report.comparison(baseline, results);
            Files.writeString(dir.resolve("comparison.md"), comparison, StandardCharsets.UTF_8);
            System.out.println(comparison);
        }
        System.out.println("Results: " + dir.toAbsolutePath());
    }

    static JsonNode runScenario(Scenario scenario, Options options, Path runDir) throws Exception {
        Files.createDirectories(runDir);
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx" + options.maxHeap);
        if (options.uiIntervalMs != null) {
            command.add("-Dflower.ui.updateIntervalMs=" + options.uiIntervalMs);
        }
        command.add("-Xlog:gc*:file=" + runDir.resolve("gc.log") + ":uptime,level,tags");
        command.add("-Dlog4j2.configurationFile=bench-log4j2.xml");
        command.add("-Dbench.logFile=" + runDir.resolve("packetui.log"));
        command.add("-Dfile.encoding=UTF-8");
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(BenchmarkRun.class.getName());
        command.add("--scenario");
        command.add(scenario.name());
        command.add("--run-dir");
        command.add(runDir.toString());
        command.addAll(options.forScenario());

        long trafficMillis = 0;
        for (Scenario.Segment segment : scenario.segments(options)) {
            trafficMillis += segment.millis();
        }
        long timeoutMillis = trafficMillis + BenchmarkRun.WARMUP_MILLIS + 3 * options.recoveryCapMillis + 120_000;

        File output = runDir.resolve("output.log").toFile();
        Process process = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(output).start();
        if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            return error(scenario, "timed out after " + timeoutMillis / 1000 + " s; see " + output);
        }
        Path resultFile = runDir.resolve("result.json");
        if (!Files.exists(resultFile)) {
            return error(scenario, "exit " + process.exitValue() + " without a result; see " + output);
        }
        return JSON.readTree(resultFile.toFile());
    }

    static JsonNode error(Scenario scenario, String message) {
        ObjectNode node = JSON.createObjectNode();
        node.put("scenario", scenario.name());
        node.put("error", message);
        return node;
    }

    static String oneLine(JsonNode run) {
        if (run.has("error")) {
            return String.format("%-28s ERROR %s", run.path("scenario").asText(), run.path("error").asText());
        }
        return String.format("%-28s %8.0f pps  latency p99 %8.2f ms  fx wait p99 %8.1f ms  recovery %s  peak heap %6.0f MB  accuracy %s",
                run.path("scenario").asText(),
                run.path("traffic").path("achievedPps").asDouble(),
                run.path("decisionLatencyMs").path("p99").asDouble(),
                run.path("fxQueue").path("waitDuringTrafficMs").path("p99").asDouble(),
                run.path("fxQueue").path("recovered").asBoolean()
                        ? String.format("%7.0f ms", run.path("fxQueue").path("recoveryMs").asDouble()) : "  NOT DRAINED",
                run.path("memory").path("peakHeapMB").asDouble(),
                !run.path("accuracy").path("checked").asBoolean() ? "not checked"
                        : run.path("accuracy").path("ok").asBoolean() ? "ok"
                        : "FAILED " + run.path("accuracy").path("failures"));
    }

    static Map<String, Object> meta(Options options) {
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("label", options.label);
        meta.put("started", LocalDateTime.now(ZoneId.systemDefault()).toString());
        meta.put("commit", git("rev-parse", "HEAD"));
        String status = git("status", "--porcelain");
        meta.put("workingTreeChanges", status == null ? null : status.isBlank() ? List.of() : List.of(status.split("\n")));
        meta.put("java", System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version"));
        meta.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        meta.put("cores", Runtime.getRuntime().availableProcessors());
        meta.put("loadAverageAtStart", read("/proc/loadavg"));
        meta.put("display", System.getenv("DISPLAY"));
        meta.put("options", options.forScenario());
        meta.put("repeat", options.repeat);
        meta.put("maxHeap", options.maxHeap);
        meta.put("uiIntervalMs", options.uiIntervalMs == null ? "default (100)" : options.uiIntervalMs);
        return meta;
    }

    /** Read-only git queries, for the record; null if git isn't available. */
    static String git(String... args) {
        try {
            List<String> command = new ArrayList<>(List.of("git"));
            command.addAll(List.of(args));
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            return process.waitFor() == 0 ? out : null;
        } catch (IOException | InterruptedException e) {
            return null;
        }
    }

    static String read(String file) {
        try {
            return Files.readString(Path.of(file)).strip();
        } catch (IOException e) {
            return null;
        }
    }

    /** Runs remove their own node; this catches one left by a run that was killed. Only the benchmark's subtree. */
    static void removeLeftoverPreferences() {
        try {
            Preferences root = Preferences.userRoot();
            if (root.nodeExists(BenchmarkRun.PREFS_ROOT)) {
                root.node(BenchmarkRun.PREFS_ROOT).removeNode();
                root.flush();
            }
        } catch (Exception e) {
            System.out.println("Could not remove " + BenchmarkRun.PREFS_ROOT + " from user preferences: " + e);
        }
    }
}
