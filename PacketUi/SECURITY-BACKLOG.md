# PacketUi security hardening backlog

These three follow-ups came from the review of six FlowerNet commits from `19091ce` through `c87d25e`. The review reported no high- or medium-severity findings. All items are open. Priorities are suggested work order, not severity ratings.

## P1 — Decide how to handle packet decision failures

[DeciderServer](src/main/java/com/flower/net/packetui/server/DeciderServer.java) logs a runtime exception from the decider and allows the packet. This preserves connectivity, but the packet can pass without a completed rule decision.

- Decide whether to offer a fail-closed option and which behavior should be the default. Consider how users can restore connectivity if decisions repeatedly fail.
- Make the effective policy visible to the user. If configurable, persist the choice and define how missing or invalid settings are handled.
- Test both policies with a simulated decision failure. Verify that subsequent packets still follow the configured rules and that normal Allow and Deny decisions are unchanged.

## P2 — Validate DNS answer ownership before recording host mappings

[UpstreamDnsClient](../DnsServer/src/main/java/com/flower/net/dns/dotclient/UpstreamDnsClient.java) passes the question name and response to [ResolvedHosts](../DnsServer/src/main/java/com/flower/net/dns/dotclient/ResolvedHosts.java). PacketUi uses these mappings when matching host rules.

- Record A and AAAA addresses only when the record owner matches the queried name or is reachable through its CNAME chain.
- Test direct answers, multiple addresses, multi-hop aliases, unrelated records and alias loops. Verify that unrelated addresses never acquire the queried hostname.
- Apply the same checks to plain DNS and DNS over TLS, including cached responses.

## P3 — Evaluate UDP source-port randomization for plain DNS

[PlainDnsClient](../DnsServer/src/main/java/com/flower/net/dns/plainclient/PlainDnsClient.java) shares one UDP socket across queries. Its source port stays fixed for the lifetime of the client.

- Compare the current implementation with randomized source ports under sustained and burst traffic. Measure latency, throughput, open socket count and cleanup after shutdown.
- Preserve server address, server port, query ID and question checks. Keep TCP fallback for truncated replies and verify that each query completes only once.
- Document the trade-off and decide whether to change the socket strategy. Keep the built-in and custom DNS-over-TLS paths unchanged.
