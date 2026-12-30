package com.flower.net.dns;

import com.flower.net.dns.dotclient.ResolvedHosts;
import io.netty.handler.codec.dns.DefaultDnsResponse;
import io.netty.handler.codec.dns.DnsQuery;

import javax.annotation.Nullable;
import java.util.function.Consumer;

/** Where {@link DnsServer} sends the queries it can't answer itself: a resolver reached over some transport. */
public interface DnsUpstream {
    /**
     * Resolves the query and calls the consumer with the response.
     * The caller keeps ownership of {@code query}; it's not retained or released here.
     * The response passed to the consumer carries the original query's ID.
     * The consumer is called exactly once: with the upstream response, or with SERVFAIL if none could be obtained.
     * The consumer owns the response it receives and must release it (writing it to a channel does that).
     */
    void query(DnsQuery query, Consumer<DefaultDnsResponse> dnsResponseConsumer);

    /** The hosts resolved for callers so far, looked up by IP; null if not tracked. */
    @Nullable ResolvedHosts resolvedHosts();

    /** Releases connections and threads. Queries still in flight may go unanswered. */
    void shutdown();
}
