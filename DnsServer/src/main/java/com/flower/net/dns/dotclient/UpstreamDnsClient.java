package com.flower.net.dns.dotclient;

import com.flower.net.channelpool.ChannelPool;
import com.flower.net.dns.DnsUpstream;
import com.flower.net.utils.evictlist.EvictLinkedNode;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.codec.dns.DefaultDnsQuery;
import io.netty.handler.codec.dns.DefaultDnsQuestion;
import io.netty.handler.codec.dns.DefaultDnsResponse;
import io.netty.handler.codec.dns.DnsOpCode;
import io.netty.handler.codec.dns.DnsQuery;
import io.netty.handler.codec.dns.DnsQuestion;
import io.netty.handler.codec.dns.DnsRecord;
import io.netty.handler.codec.dns.DnsResponseCode;
import io.netty.handler.codec.dns.DnsSection;
import io.netty.handler.codec.dns.TcpDnsResponseDecoder;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.handler.timeout.IdleStateHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * What every upstream transport shares: the answer cache, resolved-host tracking, coalescing of identical queries,
 * upstream IDs, retries and the deadline after which the client gets SERVFAIL. Subclasses only send one attempt of
 * a query ({@link #sendAttempt}) and pass the responses they receive to {@link #handleQueryResp}.
 */
public abstract class UpstreamDnsClient implements DnsUpstream {
    private static final Logger LOGGER = LoggerFactory.getLogger(UpstreamDnsClient.class);

    /** Deadline for an answer from upstream, after which the client gets SERVFAIL. */
    public static final Long CALLBACK_EXPIRATION_TIMEOUT = 4000L;
    /** If no response arrives within this time, the query is sent again. */
    public static final long QUERY_ATTEMPT_TIMEOUT_MILLIS = 1200L;
    public static final int MAX_PARALLEL_CHANNELS = 3;
    public static final int MAX_QUERY_RETRY_COUNT = 2;
    /** Close idle connections before the server does (1.1.1.1 closes after 10s), so we don't write to a closing one. */
    public static final long CHANNEL_IDLE_TIMEOUT_MILLIS = 7000L;
    /** The largest message the 2-byte TCP length prefix can describe (RFC 7766 8). */
    public static final int MAX_TCP_MESSAGE_LENGTH = 65_535;

    protected final EventLoopGroup group;
    private final UpstreamQueryRegistry pendingQueries;
    private final InFlightQueries inFlight = new InFlightQueries();
    @Nullable private final ResolvedHosts resolvedHosts;
    @Nullable private final AnswerCache cache;

    /**
     * @param trackResolvedHosts whether to keep {@link #resolvedHosts()}; callers that never look IPs up
     *                           can turn it off to save its memory
     */
    protected UpstreamDnsClient(boolean useCache, boolean trackResolvedHosts) {
        this.resolvedHosts = trackResolvedHosts ? new ResolvedHosts() : null;
        this.cache = useCache ? new AnswerCache() : null;
        this.group = new NioEventLoopGroup();
        this.pendingQueries = new UpstreamQueryRegistry(group, CALLBACK_EXPIRATION_TIMEOUT, this::answerServFail);
    }

    /**
     * Sends the query upstream and calls the consumer with the response.
     * The caller keeps ownership of {@code query}; it's not retained or released here.
     * The response passed to the consumer carries the original query's ID.
     * The consumer is called exactly once: with the upstream response, or with SERVFAIL if none could be obtained.
     * The consumer owns the response it receives and must release it (writing it to a channel does that).
     * Identical queries in flight at the same time are sent upstream once and share the answer.
     */
    @Override
    public void query(DnsQuery query, Consumer<DefaultDnsResponse> dnsResponseConsumer) {
        DnsQuestion qQuestion = query.recordAt(DnsSection.QUESTION, 0);
        // The name is taken now: the query may be released before the answer arrives
        String questionName = qQuestion.name();
        ResolvedHosts hosts = resolvedHosts;
        if (hosts != null) {
            Consumer<DefaultDnsResponse> clientConsumer = dnsResponseConsumer;
            dnsResponseConsumer = response -> {
                hosts.record(questionName, response);
                clientConsumer.accept(response);
            };
        }
        if (cache != null) {
            DefaultDnsResponse response = cache.getResponseIfPresent(query);
            if (response != null) {
                LOGGER.debug("{} | Cache hit!", query.id());
                dnsResponseConsumer.accept(response);
                return;
            }
        }

        Consumer<DefaultDnsResponse> leaderConsumer = inFlight.join(query, dnsResponseConsumer);
        if (leaderConsumer == null) {
            return;
        }
        dnsResponseConsumer = leaderConsumer;

        if (cache != null) {
            // Cached before the flight ends, so later identical queries find it rather than going upstream.
            // The key is taken now: the query may be released before the answer arrives
            AnswerCache answerCache = cache;
            AnswerCache.Key key = AnswerCache.Key.of(query);
            Consumer<DefaultDnsResponse> consumer = dnsResponseConsumer;
            dnsResponseConsumer = upstreamResponse -> {
                answerCache.putResponse(key, upstreamResponse);
                consumer.accept(upstreamResponse);
            };
        }

        UpstreamQueryRegistry.PendingQuery pendingQuery;
        try {
            pendingQuery = pendingQueries.register(query.id(), qQuestion, dnsResponseConsumer);
        } catch (IllegalStateException e) {
            LOGGER.warn("{} | Can't send query upstream: {}", query.id(), e.getMessage());
            dnsResponseConsumer.accept(servFail(query.id(), qQuestion));
            return;
        }
        LOGGER.debug("{} | Sending upstream as {}", query.id(), pendingQuery.upstreamId());
        pendingQuery.attachUpstreamQuery(copyWithId(query, pendingQuery.upstreamId()));
        sendUpstream(pendingQuery, 0);
    }

    public static DefaultDnsResponse servFail(int id, DnsQuestion question) {
        DefaultDnsResponse response = new DefaultDnsResponse(id, DnsOpCode.QUERY, DnsResponseCode.SERVFAIL);
        response.setRecursionDesired(true);
        response.setRecursionAvailable(true);
        response.addRecord(DnsSection.QUESTION, new DefaultDnsQuestion(question.name(), question.type(), question.dnsClass()));
        return response;
    }

    private void answerServFail(UpstreamQueryRegistry.PendingQuery pendingQuery) {
        pendingQuery.callback().accept(servFail(pendingQuery.originalId(), pendingQuery.question()));
    }

    /**
     * Copies the query's header and records under a new ID.
     * Records are duplicated and retained, so the copy is independent of the original's reference count.
     */
    public static DnsQuery copyWithId(DnsQuery query, int id) {
        DnsQuery copy = new DefaultDnsQuery(id, query.opCode())
                .setRecursionDesired(query.isRecursionDesired())
                .setZ(query.z());
        for (DnsSection section : DnsSection.values()) {
            for (int i = 0, count = query.count(section); i < count; i++) {
                DnsRecord record = query.recordAt(section, i);
                copy.addRecord(section, DnsMessages.retainedDuplicate(record));
            }
        }
        return copy;
    }

    /**
     * Sends attempt number {@code attempt} of the query. The query is sent again if the attempt fails or no response
     * arrives in time; once retries are exhausted the query is dropped and the client gets SERVFAIL.
     */
    protected void sendUpstream(UpstreamQueryRegistry.PendingQuery pendingQuery, int attempt) {
        if (!pendingQuery.isCurrent(attempt)) {
            // Superseded before it started (see switchToStream): it neither sends nor counts against the limit
            return;
        }
        if (attempt > pendingQuery.lastAttempt(MAX_QUERY_RETRY_COUNT)) {
            LOGGER.info("{} | Upstream request failed after {} attempts", pendingQuery.originalId(), attempt);
            if (pendingQueries.cancel(pendingQuery)) {
                answerServFail(pendingQuery);
            }
            return;
        }
        pendingQueries.scheduleRetry(pendingQuery, attempt, QUERY_ATTEMPT_TIMEOUT_MILLIS, () -> {
            LOGGER.info("{} | No response to attempt# {}", pendingQuery.originalId(), attempt);
            retry(pendingQuery, attempt);
        });
        sendAttempt(pendingQuery, attempt);
    }

    /**
     * Sends the query once, without waiting for the response. If sending fails, call {@link #retry} with the same
     * attempt so the next one starts right away; a missing response is retried by the caller.
     */
    protected abstract void sendAttempt(UpstreamQueryRegistry.PendingQuery pendingQuery, int attempt);

    /** Sends the query on a pooled connection set up by {@link #addDnsHandlers}. */
    protected void sendViaPool(ChannelPool channelPool, UpstreamQueryRegistry.PendingQuery pendingQuery, int attempt) {
        channelPool.getChannel().addListener(channelFuture -> {
            if (!channelFuture.isSuccess()) {
                LOGGER.info("{} | Upstream request failed to get channel: {}", pendingQuery.originalId(),
                        String.valueOf(channelFuture.cause()));
                retry(pendingQuery, attempt);
                return;
            }
            @SuppressWarnings("unchecked")
            EvictLinkedNode<Channel> channelRecord = (EvictLinkedNode<Channel>)channelFuture.get();
            // The encoder releases the message it writes
            DnsQuery upstreamQuery = pendingQuery.retainUpstreamQuery();
            if (upstreamQuery == null) {
                // Already answered or abandoned
                return;
            }
            channelRecord.value().writeAndFlush(upstreamQuery)
                .addListener(
                    writeFuture -> {
                        if (!writeFuture.isSuccess()) {
                            channelPool.returnFailedChannel(channelRecord);
                            retry(pendingQuery, attempt);
                        } else {
                            channelPool.returnChannel(channelRecord);
                        }
                    }
                );
        });
    }

    /**
     * After a truncated answer: asks again over the stream transport, in place of the current attempt and with
     * a timer of its own (see {@link UpstreamQueryRegistry.PendingQuery#switchToStream}). Only the first call for
     * a query does anything.
     */
    protected void switchToStream(UpstreamQueryRegistry.PendingQuery pendingQuery) {
        int attempt = pendingQuery.switchToStream();
        if (attempt >= 0) {
            LOGGER.debug("{} | Truncated, asking over TCP as attempt# {}", pendingQuery.originalId(), attempt);
            sendUpstream(pendingQuery, attempt);
        }
    }

    /** Starts the next attempt, unless another failure or timeout of the same attempt already did. */
    protected void retry(UpstreamQueryRegistry.PendingQuery pendingQuery, int failedAttempt) {
        if (pendingQuery.advanceAttempt(failedAttempt)) {
            sendUpstream(pendingQuery, failedAttempt + 1);
        }
    }

    /**
     * Adds DNS-over-TCP framing and response handling to a connection (after the TLS handler, if any).
     * Connections are kept open and shared by many queries (RFC 7766): responses are matched by ID,
     * idle connections are closed, and a connection is closed on error so the pool evicts it.
     */
    public void addDnsHandlers(ChannelPipeline p) {
        p.addLast(new IdleStateHandler(0, 0, CHANNEL_IDLE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
            .addLast(new TcpDnsQueryFullHeaderEncoder())
            .addLast(new TcpDnsResponseDecoder(new DecompressingDnsRecordDecoder(), MAX_TCP_MESSAGE_LENGTH))
            .addLast(new SimpleChannelInboundHandler<DefaultDnsResponse>() {
                @Override
                protected void channelRead0(ChannelHandlerContext ctx, DefaultDnsResponse msg) {
                    handleQueryResp(msg);
                }

                @Override
                public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
                    if (evt instanceof IdleStateEvent) {
                        LOGGER.debug("Closing idle upstream connection {}", ctx.channel());
                        ctx.close();
                    } else {
                        super.userEventTriggered(ctx, evt);
                    }
                }

                @Override
                public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                    LOGGER.error("Upstream connection error, closing {}", ctx.channel(), cause);
                    ctx.close();
                }
            });
    }

    @Override
    public void shutdown() {
        group.shutdownGracefully();
    }

    /** The hosts this client has resolved for its callers, looked up by IP; null if not tracked. */
    @Override
    public @Nullable ResolvedHosts resolvedHosts() {
        return resolvedHosts;
    }

    /** Whether {@link #shutdown()} was called. */
    public boolean isShutDown() {
        return group.isShuttingDown();
    }

    InFlightQueries inFlight() {
        return inFlight;
    }

    /** The queries waiting for an upstream response. */
    protected UpstreamQueryRegistry pendingQueries() {
        return pendingQueries;
    }

    /** Doesn't take ownership of {@code msg}: the consumer gets its own copy. */
    public void handleQueryResp(DefaultDnsResponse msg) {
        UpstreamQueryRegistry.PendingQuery pendingQuery = pendingQueries.complete(msg);
        if (pendingQuery != null) {
            pendingQuery.callback().accept(DnsMessages.retainedCopy(msg, pendingQuery.originalId()));
        }
    }
}
