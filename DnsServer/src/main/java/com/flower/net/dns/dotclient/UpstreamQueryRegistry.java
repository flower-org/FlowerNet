package com.flower.net.dns.dotclient;

import io.netty.handler.codec.dns.DefaultDnsResponse;
import io.netty.handler.codec.dns.DnsQuery;
import io.netty.handler.codec.dns.DnsQuestion;
import io.netty.handler.codec.dns.DnsResponse;
import io.netty.handler.codec.dns.DnsSection;
import io.netty.util.concurrent.EventExecutorGroup;
import io.netty.util.concurrent.ScheduledFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.security.SecureRandom;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Tracks queries in flight to the upstream server.
 * Every upstream query gets its own randomly allocated ID, unique among in-flight queries, so that clients
 * that happen to use the same query ID can't receive each other's answers.
 * A response is only matched if its question also matches the question of the original query.
 * Every registered query ends exactly once: completed by a response, cancelled, or expired after the deadline,
 * in which case the expiry handler is called so the client can still be answered.
 */
public class UpstreamQueryRegistry {
    static final Logger LOGGER = LoggerFactory.getLogger(UpstreamQueryRegistry.class);

    public static final int ID_SPACE = 1 << 16;

    public static final class PendingQuery {
        private final int upstreamId;
        private final int originalId;
        private final DnsQuestion question;
        private final Consumer<DefaultDnsResponse> callback;
        @Nullable private volatile ScheduledFuture<?> timeoutFuture;
        @Nullable private volatile ScheduledFuture<?> retryFuture;
        /** Number of the current send attempt, starting at 0. Guarded by this entry, like the fields below. */
        private int attempt;
        /** The first attempt sent over a stream transport (TCP) after a truncated answer; -1 if none. */
        private int streamFromAttempt = -1;
        /** The query as sent upstream; owned by this entry and released when it finishes. */
        @Nullable private DnsQuery upstreamQuery;
        private boolean finished;

        PendingQuery(int upstreamId, int originalId, DnsQuestion question, Consumer<DefaultDnsResponse> callback) {
            this.upstreamId = upstreamId;
            this.originalId = originalId;
            this.question = question;
            this.callback = callback;
        }

        public int upstreamId() { return upstreamId; }
        public int originalId() { return originalId; }
        public DnsQuestion question() { return question; }
        public Consumer<DefaultDnsResponse> callback() { return callback; }

        public synchronized int attempt() { return attempt; }

        /** Whether {@code attempt} is still the current one: a superseded attempt mustn't send or schedule anything. */
        public synchronized boolean isCurrent(int attempt) {
            return this.attempt == attempt;
        }

        /** Moves to the next attempt if {@code fromAttempt} is still the current one; false if someone else did. */
        public synchronized boolean advanceAttempt(int fromAttempt) {
            if (attempt != fromAttempt) {
                return false;
            }
            attempt++;
            return true;
        }

        /**
         * After a truncated answer: ends the current attempt without counting it as failed, and returns the number
         * of the attempt to start in its place, which goes over a stream transport, as do all later ones.
         * Whatever was waiting for the replaced attempt (its timer, its send failing) can no longer start another.
         * The new attempt is allowed even if the replaced one was the last: retry limits stay as they were.
         * Done in one step with respect to {@link #advanceAttempt}, so a timer firing at the same moment either
         * moves on first (and its attempt is then replaced) or finds its attempt already replaced: either way only
         * one attempt is current, and only it goes over the stream transport.
         * @return the new attempt's number, or -1 if the query already switched
         */
        public synchronized int switchToStream() {
            if (streamFromAttempt >= 0) {
                return -1;
            }
            attempt++;
            streamFromAttempt = attempt;
            return attempt;
        }

        /** Whether {@code attempt} goes over a stream transport, fixed when the attempt's number was handed out. */
        public synchronized boolean usesStream(int attempt) {
            return streamFromAttempt >= 0 && attempt >= streamFromAttempt;
        }

        /** The number of the last attempt allowed, counting from 0, given {@code maxRetries} retries. */
        public synchronized int lastAttempt(int maxRetries) {
            return maxRetries + (streamFromAttempt >= 0 ? 1 : 0);
        }

        /** Hands the upstream query to this entry, which releases it when finished. */
        public synchronized void attachUpstreamQuery(DnsQuery query) {
            if (finished) {
                query.release();
            } else {
                upstreamQuery = query;
            }
        }

        /** Retains the upstream query for sending, or returns null if the query already finished. */
        @Nullable
        public synchronized DnsQuery retainUpstreamQuery() {
            DnsQuery query = upstreamQuery;
            return finished || query == null ? null : (DnsQuery) query.retain();
        }

        synchronized void finish() {
            finished = true;
            cancel(timeoutFuture);
            cancel(retryFuture);
            DnsQuery query = upstreamQuery;
            upstreamQuery = null;
            if (query != null) {
                query.release();
            }
        }

        private static void cancel(@Nullable ScheduledFuture<?> future) {
            if (future != null) {
                future.cancel(false);
            }
        }
    }

    private final ConcurrentHashMap<Integer, PendingQuery> pending = new ConcurrentHashMap<>();
    private final Random random = new SecureRandom();
    private final EventExecutorGroup scheduler;
    private final long timeoutMillis;
    private final Consumer<PendingQuery> onExpired;

    public UpstreamQueryRegistry(EventExecutorGroup scheduler, long timeoutMillis) {
        this(scheduler, timeoutMillis, entry -> { });
    }

    /** @param onExpired called with queries that got no response within {@code timeoutMillis} */
    public UpstreamQueryRegistry(EventExecutorGroup scheduler, long timeoutMillis, Consumer<PendingQuery> onExpired) {
        this.scheduler = scheduler;
        this.timeoutMillis = timeoutMillis;
        this.onExpired = onExpired;
    }

    /**
     * Registers a query and allocates a unique upstream ID for it.
     * The registration expires if no matching response arrives within the timeout.
     * @throws IllegalStateException if all 65536 IDs are in use
     */
    public PendingQuery register(int originalId, DnsQuestion question, Consumer<DefaultDnsResponse> callback) {
        while (true) {
            if (pending.size() >= ID_SPACE) {
                throw new IllegalStateException("No free upstream query IDs: " + pending.size() + " queries in flight");
            }
            int upstreamId = random.nextInt(ID_SPACE);
            PendingQuery entry = new PendingQuery(upstreamId, originalId, question, callback);
            if (pending.putIfAbsent(upstreamId, entry) == null) {
                entry.timeoutFuture = scheduler.schedule(() -> {
                    if (pending.remove(upstreamId, entry)) {
                        LOGGER.info("{} | upstream query {} for {} timed out", originalId, upstreamId, question.name());
                        entry.finish();
                        onExpired.accept(entry);
                    }
                }, timeoutMillis, TimeUnit.MILLISECONDS);
                return entry;
            }
        }
    }

    /**
     * Finds the query that the response answers, leaving it pending.
     * @return the matching query, or null if the ID is unknown or the question doesn't match
     */
    @Nullable
    public PendingQuery find(DnsResponse response) {
        PendingQuery entry = pending.get(response.id());
        if (entry == null) {
            LOGGER.info("Upstream response with unknown or expired ID {}", response.id());
            return null;
        }

        DnsQuestion responseQuestion = response.count(DnsSection.QUESTION) == 1
                ? response.recordAt(DnsSection.QUESTION, 0) : null;
        if (responseQuestion == null || !sameQuestion(entry.question, responseQuestion)) {
            LOGGER.warn("{} | upstream response {} question mismatch: expected {} {} {}, got {}",
                    entry.originalId, entry.upstreamId,
                    entry.question.name(), entry.question.type(), entry.question.dnsClass(),
                    responseQuestion == null
                        ? response.count(DnsSection.QUESTION) + " questions"
                        : responseQuestion.name() + " " + responseQuestion.type() + " " + responseQuestion.dnsClass());
            return null;
        }
        return entry;
    }

    /**
     * Finds and removes the query that the response answers.
     * @return the matching query, or null if the ID is unknown or the question doesn't match
     */
    @Nullable
    public PendingQuery complete(DnsResponse response) {
        PendingQuery entry = find(response);
        if (entry == null || !pending.remove(response.id(), entry)) {
            // No match, or completed or timed out concurrently
            return null;
        }
        entry.finish();
        return entry;
    }

    /**
     * Drops a query that won't be answered, e.g. because it ran out of retries.
     * @return true if the query was still pending, i.e. the caller is responsible for answering the client
     */
    public boolean cancel(PendingQuery entry) {
        if (pending.remove(entry.upstreamId, entry)) {
            entry.finish();
            return true;
        }
        return false;
    }

    /**
     * Runs {@code action} after the delay if the query is still pending and {@code attempt} still current then;
     * replaces any earlier scheduled retry. Does nothing if {@code attempt} is no longer current or the query
     * finished, so a superseded attempt can't replace the current attempt's timer.
     */
    public void scheduleRetry(PendingQuery entry, int attempt, long delayMillis, Runnable action) {
        synchronized (entry) {
            if (entry.finished || entry.attempt != attempt) {
                return;
            }
            PendingQuery.cancel(entry.retryFuture);
            entry.retryFuture = scheduler.schedule(() -> {
                if (pending.get(entry.upstreamId) == entry && entry.isCurrent(attempt)) {
                    action.run();
                }
            }, delayMillis, TimeUnit.MILLISECONDS);
        }
    }

    public int inFlightCount() {
        return pending.size();
    }

    /** DNS names are case-insensitive (RFC 4343). */
    public static boolean sameQuestion(DnsQuestion a, DnsQuestion b) {
        return a.name().equalsIgnoreCase(b.name())
                && a.type().equals(b.type())
                && a.dnsClass() == b.dnsClass();
    }
}
