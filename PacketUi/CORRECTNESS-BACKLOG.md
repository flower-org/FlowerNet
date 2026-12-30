# PacketUi correctness backlog

The review of commits `19091ce` through `c87d25e` identified eight non-blocking follow-ups. Priorities suggest an order for the work. The first four findings were checked against the source. The remaining four came from the review and need confirmation before implementation.

## P1 — Startup and saved data

### 1. Roll back a failed DNS start

[ServerLifecycle](src/main/java/com/flower/net/packetui/server/ServerLifecycle.java) starts the decider before DNS. An error such as a failed class initializer can bypass the exception handler and leave the decider listening while the form shows it stopped.

Ensure every unsuccessful start cleans up any resources it opened and preserves the original failure. Test with a DNS launcher that throws an initialization error. Verify the socket disappears, the decider stops and a subsequent start succeeds.

### 2. Claim saved rules only after successful restoration

[RuleListsPreferences](../Ruler/src/main/java/com/flower/net/ruler/forms/traffic/RuleListsPreferences.java) claims a key after parsing but before constructing and adding the restored list. If construction fails, recovery can skip the key and the next save can delete it. The review found no ordinary input that triggers this failure.

Move the ownership change after successful restoration. Simulate a failure between parsing and adding the list, then verify the stored data survives a save and restart.

## P2 — Packet processing and benchmarks

### 3. Preserve the rule lookup cache on duplicate auto-adds

[AllowDenyConnectionFilter](../NetCore/src/main/java/com/flower/net/conntrack/allowdenylist/AllowDenyConnectionFilter.java) can notify listeners when an address rule already exists. With an inactive auto-add target, repeated packets can invalidate the lookup cache without changing the rules.

Notify listeners only for actual changes. Check duplicate inserts, new rules and replacements. Verify repeated traffic leaves the inactive list inactive and packet decisions unchanged.

### 4. Validate the benchmark baseline before traffic starts

The [benchmark README](benchmark/README.md) includes the module name in paths that the Gradle task resolves from inside PacketUi. [PacketUiBenchmark](src/benchmark/java/com/flower/net/packetui/bench/PacketUiBenchmark.java) reads the baseline after the scenarios finish, so a bad path can waste a full run.

Use `--baseline benchmark/baseline-19091ce/results.json` and `--baseline benchmark/phase2-19091ce/results.json` in the Gradle examples. Verify a missing or unreadable baseline fails before the first scenario and both documented paths produce a comparison in a short run.

### 5. Measure periodic saves under continuous auto-add

[TrafficControlForm](../Ruler/src/main/java/com/flower/net/ruler/forms/traffic/TrafficControlForm.java) can serialize all untitled lists on the JavaFX thread every ten seconds. The impact on responsiveness is unmeasured.

Measure save duration and JavaFX queue delay across several save cycles with large lists. If saves cause stalls, evaluate background persistence while preserving save order and the latest edits on exit.

## P3 — Recovery controls, input and DNS

### 6. Give users control over repeated recovery warnings

Check startup with a permanently unreadable list. Consider export, warning dismissal and explicit discard as separate actions. Dismissing the warning should preserve all recoverable data.

### 7. Handle DNS settings that exceed the Preferences limit

Check [ServerForm](src/main/java/com/flower/net/packetui/forms/ServerForm.java) with pasted server addresses and certificate paths at and above 8,192 characters. Handle oversized edits without an uncaught exception or loss of the last saved value. Make any unsaved state visible.

### 8. Evaluate plain DNS source-port randomization

Track this shared finding under P3 in the [security backlog](SECURITY-BACKLOG.md).
