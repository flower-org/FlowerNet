package com.flower.net.packetui.bench;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One benchmark scenario: what the Traffic Control tab is set to, which destinations the packets go to, and the shape
 * of the traffic. Rates come from {@link Options}, so one set of scenarios serves any machine.
 * {@code pool} is the number of destinations cycled through, 0 for a new destination per packet; {@code resolved}
 * says whether the pool's IPs are in the DNS server's resolved hosts, as most real traffic's are.
 */
record Scenario(String name, String description, Capture capture, int captureLimit, boolean autoAdd,
                int pool, boolean resolved, Traffic traffic) {

    enum Capture {
        OFF(false, false), STATS(true, false), RAW(false, true), BOTH(true, true);

        final boolean stats;
        final boolean raw;

        Capture(boolean stats, boolean raw) {
            this.stats = stats;
            this.raw = raw;
        }
    }

    enum Traffic { SUSTAINED, BURST, MAX }

    /** A stretch of traffic at a constant rate. {@code pps} 0 is a pause; {@link #MAX_RATE} is as fast as accepted. */
    record Segment(double pps, long millis) { }

    static final double MAX_RATE = Double.POSITIVE_INFINITY;

    boolean unique() {
        return pool == 0;
    }

    /** The traffic, as segments, under these options. */
    List<Segment> segments(Options options) {
        List<Segment> segments = new ArrayList<>();
        switch (traffic) {
            case SUSTAINED -> segments.add(new Segment(rate(options),
                    autoAdd && unique() ? options.autoAddUniqueMillis : options.sustainedMillis));
            case BURST -> {
                for (int i = 0; i < options.bursts; i++) {
                    if (i > 0) {
                        segments.add(new Segment(0, options.burstGapMillis));
                    }
                    segments.add(new Segment(options.burstRate, options.burstMillis));
                }
            }
            case MAX -> segments.add(new Segment(MAX_RATE, options.maxMillis));
        }
        return segments;
    }

    /**
     * The sustained rate. Auto-add to new destinations adds a rule per packet; at the full sustained rate it builds
     * tens of thousands of rules, so it runs at its own rate (see {@link Options#autoAddUniqueRate}).
     */
    double rate(Options options) {
        return autoAdd && unique() ? options.autoAddUniqueRate : options.sustainedRate;
    }

    /** The scenarios, by name, in the order they run. */
    static Map<String, Scenario> all() {
        Map<String, Scenario> all = new LinkedHashMap<>();
        for (Traffic traffic : List.of(Traffic.SUSTAINED, Traffic.BURST, Traffic.MAX)) {
            add(all, "off", "Both capture tabs off", Capture.OFF, 50, false, 500, traffic);
        }
        for (Traffic traffic : List.of(Traffic.SUSTAINED, Traffic.BURST)) {
            add(all, "stats50", "Capture Stats on, limit 50", Capture.STATS, 50, false, 500, traffic);
            add(all, "raw50", "Raw Capture on, limit 50", Capture.RAW, 50, false, 500, traffic);
        }
        for (Traffic traffic : List.of(Traffic.SUSTAINED, Traffic.BURST, Traffic.MAX)) {
            add(all, "both50", "Both capture tabs on, limit 50", Capture.BOTH, 50, false, 500, traffic);
        }
        // A matched pair: the same 2000 destinations and traffic, only the capture limit differs
        for (Traffic traffic : List.of(Traffic.SUSTAINED, Traffic.BURST)) {
            add(all, "both50-d2000", "Both capture tabs on, limit 50, 2000 destinations", Capture.BOTH, 50, false,
                    2000, traffic);
            add(all, "both5000", "Both capture tabs on, limit 5000, 2000 destinations", Capture.BOTH, 5000, false,
                    2000, traffic);
        }
        add(all, "both50-unique", "Both capture tabs on, limit 50, a new destination per packet", Capture.BOTH, 50,
                false, 0, Traffic.SUSTAINED);
        for (Traffic traffic : List.of(Traffic.SUSTAINED, Traffic.BURST)) {
            add(all, "autoadd-repeated", "Auto-Allow, both capture tabs on (limit 50), 500 destinations",
                    Capture.BOTH, 50, true, 500, traffic);
        }
        add(all, "autoadd-unique", "Auto-Allow, both capture tabs on (limit 50), a new destination per packet",
                Capture.BOTH, 50, true, 0, Traffic.SUSTAINED);
        return all;
    }

    private static void add(Map<String, Scenario> all, String base, String description, Capture capture, int limit,
                            boolean autoAdd, int pool, Traffic traffic) {
        String name = base + "-" + traffic.name().toLowerCase();
        all.put(name, new Scenario(name, description, capture, limit, autoAdd, pool, pool > 0, traffic));
    }
}
