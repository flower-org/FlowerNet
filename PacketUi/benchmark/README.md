# PacketUi performance benchmark

Measures the packet path that runs for every packet nfbridge queues (`DeciderServer` →
`ConnectionFilterDecider` → `TrafficControlForm` with its capture tabs), including the JavaFX work it
schedules. It runs the production classes unchanged, in a separate JVM per scenario, against a socket of its own:
it never talks to a running PacketUi or nfbridge.

Run it the same way before and after each optimization and compare:

```
gradle :PacketUi:benchmark -PbenchArgs="--label baseline"
gradle :PacketUi:benchmark -PbenchArgs="--label batch-capture --baseline PacketUi/benchmark/baseline-19091ce/results.json"
gradle :PacketUi:benchmark -PbenchArgs="--label interval-50 --ui-interval-ms 50 --baseline PacketUi/benchmark/phase2-19091ce/results.json"
```

The full run takes about 50 minutes (18 scenarios, 3 runs each). For a quick check:
`-PbenchArgs="--scenarios both50-sustained,both50-burst --repeat 1"`. `--scenarios list` lists the scenarios,
`--help` the options.

## Before running

- **It uses several cores.** A scenario JVM uses up to about 4 cores while traffic runs (the decider, the JavaFX
  thread, rendering, GC and JIT). On a machine that also routes live traffic through PacketUi, run it at a quiet
  time: the benchmark slows the live app down, and the live app makes the numbers noisier.
- **It opens a window** on `$DISPLAY` for every run (top left, 1024×768), because rendering is part of the JavaFX
  work. `--no-show` skips that, but then rendering isn't measured.
- **Settings and logs are its own.** Each run uses a Preferences node under `com/flower/net/packetui/benchmark`,
  removed when it ends, and logs into its run folder. The running PacketUi's settings
  (`com/flower/net/packetui/trafficControl`) and `PacketUI.log` aren't touched.

## Results

Each run writes to `PacketUi/build/benchmark/<time>[-label]/`:

- `results.json`: every run in full, the medians per scenario, and the machine, commit, and options used.
- `summary.md`: the medians as a table.
- `comparison.md`: with `--baseline`, each metric against the baseline's median.
- `runs/<scenario>-r<n>/`: the run's `result.json`, `gc.log` (`-Xlog:gc*`), PacketUi's log, and JVM output.

The baseline for commit 19091ce is kept in `PacketUi/benchmark/baseline-19091ce/`.

## How a run works

1. A JVM starts with `-Xmx3942m`, the heap limit PacketUi gets by default on the reference machine (it ships
   without `-Xmx`). It builds a `TrafficControlForm` in a shown window, with:
   - the filtering mode set to Allow;
   - direct IP access allowed;
   - one empty, active rule list, selected as the auto-add target;
   - the scenario's capture tabs and limits.

   The capture tab on screen is Capture Stats, or Raw Capture when that's the only one on.
2. `ConnectionFilterDecider` gets the form as its filter, internal subnets `192.168.0.0/16`, and a
   `ResolvedHosts` in which the scenario's destinations resolve to names, as they would through PacketUi's DNS.
3. `DeciderServer` listens on a temporary Unix socket. A load generator speaks nfbridge's protocol to it:
   - It sends headers-only IPv4 TCP packets from `192.168.1.10` to `100.64.x.x:443` at the `LOCAL_OUT` hook.
   - At most `--window` (4096) requests are in flight. nfbridge's real queue depth isn't known here; this is a
     setting.
4. **Warm-up:** 5 s of traffic to 50 destinations of its own. The capture tables are then cleared, the counters'
   values noted, and the queue drained.
5. **Measured traffic** follows the scenario's shape (below). The load is open loop: each packet is due at a fixed
   time, and its decision latency counts from then. When the decider falls behind, the wait shows up in the
   latency; it doesn't quietly lower the load.
6. **Recovery:** after the last answer, the run waits until both of these hold, up to `--recovery-cap-seconds`
   (120):
   - **The queue barrier has passed:** a task posted to the JavaFX thread has run, so everything queued before it
     has.
   - **The UI shows all of the traffic:**
     - the counter label shows the full total;
     - Raw Capture's last row is the last packet, and it has the expected number of rows;
     - Capture Stats has the expected number of rows, including the last packet's destination, and when nothing
       was evicted, its counts add up to the packets sent;
     - auto-add has made every rule.

   The barrier alone isn't enough once updates are batched, since it can pass while a batch is still pending.
   Each passing check is followed by a final barrier. The run then allows 1.5 s for the debounced rule-list save,
   and checks accuracy.

## Scenarios

| Scenario | Capture tabs | Limit | Destinations | Auto-add |
|---|---|---:|---|---|
| `off-*` | none | — | 500 | no |
| `stats50-*` | Capture Stats | 50 | 500 | no |
| `raw50-*` | Raw Capture | 50 | 500 | no |
| `both50-*` | both | 50 | 500 | no |
| `both50-d2000-*` | both | 50 | 2000 | no |
| `both5000-*` | both | 5000 | 2000 | no |
| `both50-unique-sustained` | both | 50 | a new one per packet | no |
| `autoadd-repeated-*` | both | 50 | 500 | Auto-Allow |
| `autoadd-unique-sustained` | both | 50 | a new one per packet | Auto-Allow |

Traffic shapes:

- `sustained`: `--sustained-rate` (2000 pps) for `--sustained-seconds` (20).
- `burst`: `--bursts` (4) of `--burst-rate` (20000 pps) for `--burst-seconds` (1), with `--burst-gap-seconds` (2)
  between them.
- `max`: as fast as the decider answers, for `--max-seconds` (10). This measures capacity.

`autoadd-unique-sustained` runs at `--autoadd-unique-rate` (500 pps) for `--autoadd-unique-seconds` (10). It
adds a rule for every packet, which at 2000 pps for 20 s would mean 40,000 rules.

With 500 destinations and a limit of 50, Capture Stats keeps replacing entries, as it does with real traffic to
many hosts. With 2000 destinations and a limit of 5000, nothing is evicted, so every count can be checked
exactly.

`both50-d2000-*` and `both5000-*` are a matched pair: the same 2000 destinations and the same traffic, with only
the capture limit differing. Compare them to see what the limit alone costs. Comparing `both50-*` with
`both5000-*` changes the number of destinations too.

## Metrics

| Metric | Meaning |
|---|---|
| Achieved pps | Answers per second, from the first packet sent to the last answer. For `burst` this includes the gaps, so compare it with the offered rate (`traffic.offeredPps`). |
| Decision p50/p95/p99/max | From when each packet was due to when its answer arrived: what nfbridge, and the packet, waited. |
| FX wait p50/p95/p99/max | A probe posts a task to the JavaFX thread every 10 ms during the traffic and records how long it waited. Any UI update, including a click's response, would have waited as long. |
| FX recovery | From the last answer until the UI showed all of the traffic and the queue barrier had passed (see How a run works, step 6). Shown as "not drained" if it took longer than the cap; accuracy isn't checked then, and `fxQueue.uiIncomplete` says what was still missing. `fxQueue.queueBarrierMs` and `fxQueue.uiCompleteMs` give the two parts separately. |
| CPU | Cores used by the whole process, and the share of one core used by the JavaFX thread, the decider thread, rendering, and the rest. `GC+JIT cores` is process time outside Java threads. The load generator's own share is listed separately (`benchmarkCore`). |
| Allocation | Bytes allocated by every thread except the load generator, measured two ways. During the traffic only, per second and per packet (`allocationMBPerSecond`, `allocationBytesPerPacket`). Through recovery, so the JavaFX work the traffic left queued counts too (`allocationThroughRecoveryMB`, `allocationThroughRecoveryBytesPerPacket`; the summary column "Alloc B/packet incl. recovery"). The through-recovery figures are complete only when the run recovered (`throughRecoveryComplete`). The JavaFX and decider threads' own totals are also given. |
| Heap | Heap in use at the start, at the end of the traffic, and at its peak (sampled every 50 ms). Retained heap is what is still in use after a full GC once the queue has drained. All heap figures exclude the benchmark's own arrays (`benchmarkArraysMB`). |
| GC | Stop-the-world pauses during traffic and recovery: count, total, longest, and full GCs. Concurrent G1 work and the benchmark's own `System.gc()` calls are excluded. |
| Accuracy | Counted as the user would see them, after the queue drained. The packet, allowed, and prohibited counters must equal what was sent, and the counter label must show them. Capture Stats must have `min(limit, destinations)` rows, each with a count no higher than the destination's packets, and exactly equal when nothing was evicted. Capture Stats as displayed must be in the table's sort order (most recent access first). Raw Capture must hold the last `min(limit, packets)` packets in order. One second into the traffic the run selects the top row of each capture table; if that row is still there at the end, it must still be the selected row (`statsSelection` / `rawSelection`: kept, evicted or none; lost is a failure). Auto-add must have added one rule per destination, and the rule lists must save to preferences without errors and read back with the same number of rules in the target list (`persistErrors`, `persistedRules`). |

## Limits

- Headers-only IPv4 TCP only, to one port; no IPv6, UDP, ICMP, or fragments.
- The rule lists start empty, apart from auto-add: lookups always miss and fall to the filtering mode.
- The window shows Traffic Control directly. In PacketUi it is a tab, and the Server tab is selected at start; a
  hidden tab renders less.
- Runs vary by roughly 10 to 15% on a desktop machine, more when it is busy. Use the medians, look at `runs` in
  `results.json`, and compare on the same machine.
- `meta.loadAverageAtStart` and `meta.workingTreeChanges` in `results.json` record the conditions of each run.
