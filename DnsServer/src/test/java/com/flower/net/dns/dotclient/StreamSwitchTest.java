package com.flower.net.dns.dotclient;

import io.netty.handler.codec.dns.DefaultDnsQuery;
import io.netty.handler.codec.dns.DefaultDnsQuestion;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsResponseCode;
import io.netty.handler.codec.dns.DnsSection;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The switch to TCP after a truncated answer, against the UDP attempt's retry timer firing at the same moment.
 * The interleavings are driven by hand, so these don't depend on timing.
 */
@Timeout(30)
class StreamSwitchTest {
    /** Records each attempt it's asked to send, and how; sends nothing. */
    static final class RecordingClient extends UpstreamDnsClient {
        final List<String> sends = Collections.synchronizedList(new ArrayList<>());
        final List<UpstreamQueryRegistry.PendingQuery> queries = Collections.synchronizedList(new ArrayList<>());
        final List<DnsResponseCode> answers = Collections.synchronizedList(new ArrayList<>());

        RecordingClient() {
            super(false, false);
        }

        @Override
        protected void sendAttempt(UpstreamQueryRegistry.PendingQuery pendingQuery, int attempt) {
            queries.add(pendingQuery);
            sends.add(attempt + (pendingQuery.usesStream(attempt) ? " tcp" : " udp"));
        }

        UpstreamQueryRegistry.PendingQuery ask() {
            DefaultDnsQuery query = new DefaultDnsQuery(7);
            query.addRecord(DnsSection.QUESTION, new DefaultDnsQuestion("example.org.", DnsRecordType.A));
            query(query, response -> {
                answers.add(response.code());
                response.release();
            });
            query.release();
            return queries.get(0);
        }

        /** What the UDP attempt's timer does when it fires (or its send fails). */
        void timerFires(UpstreamQueryRegistry.PendingQuery pendingQuery, int attempt) {
            retry(pendingQuery, attempt);
        }
    }

    final List<UpstreamDnsClient> clients = new ArrayList<>();
    final DefaultEventExecutorGroup scheduler = new DefaultEventExecutorGroup(1);

    @AfterEach
    void tearDown() {
        clients.forEach(UpstreamDnsClient::shutdown);
        scheduler.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
    }

    RecordingClient client() {
        RecordingClient client = new RecordingClient();
        clients.add(client);
        return client;
    }

    @Test
    void timerFiringJustBeforeTheSwitchLeadsToOneTcpAttempt() {
        RecordingClient client = client();
        UpstreamQueryRegistry.PendingQuery query = client.ask();

        client.timerFires(query, 0);      // UDP attempt 0 times out: attempt 1 goes out over UDP
        client.switchToStream(query);     // then the truncated answer to attempt 0 arrives

        assertEquals(List.of("0 udp", "1 udp", "2 tcp"), client.sends);
        // Attempt 1 was replaced: its timer, or its send failing, can't start anything
        client.timerFires(query, 1);
        assertEquals(List.of("0 udp", "1 udp", "2 tcp"), client.sends);
        assertEquals(List.of(), client.answers);
    }

    @Test
    void timerFiringJustAfterTheSwitchDoesNothing() {
        RecordingClient client = client();
        UpstreamQueryRegistry.PendingQuery query = client.ask();

        client.switchToStream(query);
        client.timerFires(query, 0);      // the replaced UDP attempt's timer, already running

        assertEquals(List.of("0 udp", "1 tcp"), client.sends);
        assertEquals(List.of(), client.answers);
    }

    @Test
    void timerThatMovedOnButHasNotSentYetIsSuperseded() {
        RecordingClient client = client();
        UpstreamQueryRegistry.PendingQuery query = client.ask();

        // The timer has advanced to attempt 1 but not yet sent it when the switch happens
        assertTrue(query.advanceAttempt(0));
        client.switchToStream(query);     // attempt 2, over TCP
        client.sendUpstream(query, 1);    // the timer's thread resumes

        assertEquals(List.of("0 udp", "2 tcp"), client.sends, "the superseded attempt 1 isn't sent at all");
        assertEquals(List.of(), client.answers);
    }

    @Test
    void onlyTheFirstTruncatedAnswerSwitches() {
        RecordingClient client = client();
        UpstreamQueryRegistry.PendingQuery query = client.ask();

        client.switchToStream(query);
        client.switchToStream(query);

        assertEquals(List.of("0 udp", "1 tcp"), client.sends);
    }

    @Test
    void switchOnTheLastAttemptStillSendsOverTcpAndKeepsTheLimit() {
        RecordingClient client = client();
        UpstreamQueryRegistry.PendingQuery query = client.ask();
        for (int attempt = 0; attempt < UpstreamDnsClient.MAX_QUERY_RETRY_COUNT; attempt++) {
            client.timerFires(query, attempt);
        }

        client.switchToStream(query);
        int tcpAttempt = UpstreamDnsClient.MAX_QUERY_RETRY_COUNT + 1;
        assertEquals(tcpAttempt + " tcp", client.sends.get(client.sends.size() - 1));
        assertEquals(List.of(), client.answers);

        // The TCP attempt fails: that's the end, with one SERVFAIL
        client.timerFires(query, tcpAttempt);
        assertEquals(tcpAttempt + 1, client.sends.size());
        assertEquals(List.of(DnsResponseCode.SERVFAIL), client.answers);
        client.timerFires(query, tcpAttempt);
        assertEquals(List.of(DnsResponseCode.SERVFAIL), client.answers);
    }

    @Test
    void racingTimerAndSwitchNeverSendTwoTcpAttempts() throws Exception {
        // Not deterministic in which goes first, but every interleaving must meet the same invariant
        for (int round = 0; round < 500; round++) {
            RecordingClient client = client();
            UpstreamQueryRegistry.PendingQuery query = client.ask();
            CyclicBarrier start = new CyclicBarrier(2);
            Thread timer = new Thread(() -> {
                await(start);
                client.timerFires(query, 0);
            });
            timer.start();
            await(start);
            client.switchToStream(query);
            timer.join();

            String sends = "round " + round + ": " + client.sends;
            List<String> tcp = client.sends.stream().filter(send -> send.endsWith("tcp")).toList();
            assertEquals(1, tcp.size(), sends);
            // The current attempt is that TCP one, and only it has a retry timer
            assertTrue(query.usesStream(query.attempt()), sends);
            assertEquals(query.attempt() + " tcp", tcp.get(0), sends);
            // At most one other UDP send: the timer's attempt, if it got past its last check just before the switch.
            // It can't start anything (checked by the deterministic tests above)
            assertTrue(client.sends.size() <= 3, sends);
            assertEquals(List.of(), client.answers);
            client.shutdown();
            clients.remove(client);
        }
    }

    static void await(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---- the registry's retry timers ----

    UpstreamQueryRegistry.PendingQuery register(UpstreamQueryRegistry registry) {
        return registry.register(7, new DefaultDnsQuestion("example.org.", DnsRecordType.A), response -> { });
    }

    @Test
    void retryTimerOfAReplacedAttemptDoesNotRun() throws Exception {
        UpstreamQueryRegistry registry = new UpstreamQueryRegistry(scheduler, 10_000);
        UpstreamQueryRegistry.PendingQuery query = register(registry);
        AtomicInteger runs = new AtomicInteger();

        registry.scheduleRetry(query, 0, 50, runs::incrementAndGet);
        assertEquals(1, query.switchToStream());
        Thread.sleep(200);

        assertEquals(0, runs.get());
    }

    @Test
    void retryTimerCanOnlyBeScheduledForTheCurrentAttempt() throws Exception {
        UpstreamQueryRegistry registry = new UpstreamQueryRegistry(scheduler, 10_000);
        UpstreamQueryRegistry.PendingQuery query = register(registry);
        CountDownLatch current = new CountDownLatch(1);
        AtomicInteger stale = new AtomicInteger();

        assertEquals(1, query.switchToStream());
        registry.scheduleRetry(query, 1, 50, current::countDown);
        // A superseded attempt arriving late mustn't replace the current attempt's timer
        registry.scheduleRetry(query, 0, 50, stale::incrementAndGet);

        assertTrue(current.await(5, TimeUnit.SECONDS), "the current attempt's timer still runs");
        Thread.sleep(100);
        assertEquals(0, stale.get());
    }

    @Test
    void attemptBookkeeping() {
        UpstreamQueryRegistry registry = new UpstreamQueryRegistry(scheduler, 10_000);
        UpstreamQueryRegistry.PendingQuery query = register(registry);
        assertEquals(2, query.lastAttempt(2));
        assertFalse(query.usesStream(0));

        assertTrue(query.advanceAttempt(0));
        assertEquals(2, query.switchToStream());
        assertEquals(-1, query.switchToStream());
        assertFalse(query.advanceAttempt(1), "the replaced attempt can't move on");
        assertFalse(query.usesStream(1));
        assertTrue(query.usesStream(2));
        assertTrue(query.usesStream(3));
        assertTrue(query.isCurrent(2));
        assertEquals(3, query.lastAttempt(2));
    }
}
