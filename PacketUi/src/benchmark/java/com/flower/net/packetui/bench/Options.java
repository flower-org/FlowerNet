package com.flower.net.packetui.bench;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Command-line options, shared by the driver and the per-scenario JVMs (which get them passed on). */
final class Options {
    /** Packets per second of sustained traffic */
    double sustainedRate = 2_000;
    long sustainedMillis = 20_000;
    /** Packets per second within a burst */
    double burstRate = 20_000;
    long burstMillis = 1_000;
    long burstGapMillis = 2_000;
    int bursts = 4;
    long maxMillis = 10_000;
    /** Sustained rate for auto-add to a new destination per packet: every packet adds a rule */
    double autoAddUniqueRate = 500;
    long autoAddUniqueMillis = 10_000;
    /** Requests nfbridge may have outstanding; the load stops being sent while this many are unanswered */
    int window = 4_096;
    /** How long to wait for the JavaFX queue to drain once traffic stops before giving up */
    long recoveryCapMillis = 120_000;
    /** Runs of each scenario; medians are reported */
    int repeat = 3;
    /** Scenario names to run; all if empty */
    List<String> scenarios = new ArrayList<>();
    /** Show the window (rendering is part of the JavaFX work); off only for machines without a display */
    boolean show = true;
    /** The production JVM's heap limit: PacketUi ships without -Xmx, which gives 3.85 GiB on the reference machine */
    String maxHeap = "3942m";
    /** UI update interval for live traffic views (flower.ui.updateIntervalMs); null keeps the application default */
    @javax.annotation.Nullable String uiIntervalMs;
    Path out = Path.of("build", "benchmark");
    /** Earlier results.json to compare with */
    Path baseline = null;
    /** Label for this run in the results, e.g. the commit or the optimization being measured */
    String label = "";

    static Options parse(String[] args) {
        Options o = new Options();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            String value = i + 1 < args.length ? args[i + 1] : null;
            switch (arg) {
                case "--sustained-rate" -> { o.sustainedRate = Double.parseDouble(need(arg, value)); i++; }
                case "--sustained-seconds" -> { o.sustainedMillis = seconds(need(arg, value)); i++; }
                case "--burst-rate" -> { o.burstRate = Double.parseDouble(need(arg, value)); i++; }
                case "--burst-seconds" -> { o.burstMillis = seconds(need(arg, value)); i++; }
                case "--burst-gap-seconds" -> { o.burstGapMillis = seconds(need(arg, value)); i++; }
                case "--bursts" -> { o.bursts = Integer.parseInt(need(arg, value)); i++; }
                case "--max-seconds" -> { o.maxMillis = seconds(need(arg, value)); i++; }
                case "--autoadd-unique-rate" -> { o.autoAddUniqueRate = Double.parseDouble(need(arg, value)); i++; }
                case "--autoadd-unique-seconds" -> { o.autoAddUniqueMillis = seconds(need(arg, value)); i++; }
                case "--window" -> { o.window = Integer.parseInt(need(arg, value)); i++; }
                case "--recovery-cap-seconds" -> { o.recoveryCapMillis = seconds(need(arg, value)); i++; }
                case "--repeat" -> { o.repeat = Integer.parseInt(need(arg, value)); i++; }
                case "--scenarios" -> {
                    for (String name : need(arg, value).split(",", -1)) {
                        if (!name.isBlank()) {
                            o.scenarios.add(name.trim());
                        }
                    }
                    i++;
                }
                case "--no-show" -> o.show = false;
                case "--max-heap" -> { o.maxHeap = need(arg, value); i++; }
                case "--ui-interval-ms" -> {
                    o.uiIntervalMs = need(arg, value);
                    if (!o.uiIntervalMs.matches("\\d+")) {
                        throw new IllegalArgumentException("--ui-interval-ms needs a whole number of milliseconds");
                    }
                    i++;
                }
                case "--out" -> { o.out = Path.of(need(arg, value)); i++; }
                case "--baseline" -> { o.baseline = Path.of(need(arg, value)); i++; }
                case "--label" -> { o.label = need(arg, value); i++; }
                case "--help", "-h" -> {
                    System.out.println(usage());
                    System.exit(0);
                }
                default -> throw new IllegalArgumentException("Unknown option " + arg + "\n" + usage());
            }
        }
        if (o.window < 1 || o.repeat < 1 || o.sustainedRate <= 0 || o.burstRate <= 0 || o.autoAddUniqueRate <= 0) {
            throw new IllegalArgumentException("window, repeat and rates must be positive");
        }
        return o;
    }

    /** The options a scenario JVM needs, as arguments. */
    List<String> forScenario() {
        List<String> args = new ArrayList<>(List.of(
                "--sustained-rate", Double.toString(sustainedRate),
                "--sustained-seconds", Double.toString(sustainedMillis / 1000.0),
                "--burst-rate", Double.toString(burstRate),
                "--burst-seconds", Double.toString(burstMillis / 1000.0),
                "--burst-gap-seconds", Double.toString(burstGapMillis / 1000.0),
                "--bursts", Integer.toString(bursts),
                "--max-seconds", Double.toString(maxMillis / 1000.0),
                "--autoadd-unique-rate", Double.toString(autoAddUniqueRate),
                "--autoadd-unique-seconds", Double.toString(autoAddUniqueMillis / 1000.0),
                "--window", Integer.toString(window),
                "--recovery-cap-seconds", Double.toString(recoveryCapMillis / 1000.0)));
        if (!show) {
            args.add("--no-show");
        }
        return args;
    }

    private static String need(String option, String value) {
        if (value == null) {
            throw new IllegalArgumentException(option + " needs a value");
        }
        return value;
    }

    private static long seconds(String value) {
        return Math.round(Double.parseDouble(value) * 1000);
    }

    static String usage() {
        return """
                PacketUi benchmark (see PacketUi/benchmark/README.md)
                  --scenarios a,b,c          run only these (default: all; --scenarios list prints them)
                  --repeat N                 runs per scenario, medians reported (default 3)
                  --label TEXT               names this run in the results (e.g. the optimization measured)
                  --baseline results.json    compare with an earlier run
                  --out DIR                  where results go (default build/benchmark)
                  --sustained-rate PPS       default 2000, for --sustained-seconds (default 20)
                  --burst-rate PPS           default 20000, --bursts (4) of --burst-seconds (1), --burst-gap-seconds (2)
                  --max-seconds S            length of the as-fast-as-possible scenarios (default 10)
                  --autoadd-unique-rate PPS  default 500, for --autoadd-unique-seconds (default 10)
                  --window N                 most requests in flight, like nfbridge's queue (default 4096)
                  --recovery-cap-seconds S   longest wait for the JavaFX queue to drain (default 120)
                  --max-heap SIZE            scenario JVM -Xmx (default 3942m, the production default here)
                  --ui-interval-ms N         UI update interval of the capture views and counters (default: app default, 100)
                  --no-show                  don't show the window (only without a display; skips rendering)
                """;
    }
}
