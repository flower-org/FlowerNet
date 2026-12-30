package com.flower.net.dns;

import com.flower.net.dns.dotclient.DnsOverTlsClient;
import com.flower.net.dns.dotclient.UpstreamDnsClient;
import com.flower.net.dns.plainclient.PlainDnsClient;
import io.netty.buffer.ByteBufUtil;
import io.netty.handler.codec.dns.DefaultDnsQuery;
import io.netty.handler.codec.dns.DefaultDnsQuestion;
import io.netty.handler.codec.dns.DnsRawRecord;
import io.netty.handler.codec.dns.DnsRecordType;
import io.netty.handler.codec.dns.DnsResponseCode;
import io.netty.handler.codec.dns.DnsSection;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import javax.annotation.Nullable;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** User-chosen upstreams, regular DNS and DNS over TLS, against resolvers on loopback. */
@Timeout(60)
class CustomUpstreamTest {
    final List<AutoCloseable> resources = new ArrayList<>();
    final List<SelfSignedCertificate> certificates = new ArrayList<>();
    final List<DnsUpstream> clients = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        clients.forEach(DnsUpstream::shutdown);
        for (AutoCloseable resource : resources) {
            resource.close();
        }
        certificates.forEach(SelfSignedCertificate::delete);
    }

    TestResolver plainResolver(int... address) throws Exception {
        TestResolver resolver = TestResolver.plain(address);
        resources.add(resolver);
        return resolver;
    }

    SelfSignedCertificate certificate() throws Exception {
        SelfSignedCertificate certificate = new SelfSignedCertificate();
        certificates.add(certificate);
        return certificate;
    }

    TestResolver tlsResolver(SelfSignedCertificate certificate, int... address) throws Exception {
        TestResolver resolver = TestResolver.tls(certificate, address);
        resources.add(resolver);
        return resolver;
    }

    PlainDnsClient plainClient(TestResolver resolver, boolean useCache) throws Exception {
        PlainDnsClient client = new PlainDnsClient(resolver.host(), resolver.port(), useCache);
        clients.add(client);
        return client;
    }

    /** Trusts only {@code trusted}, loaded from its PEM file as the UI does. */
    DnsOverTlsClient tlsClient(TestResolver resolver, SelfSignedCertificate trusted, boolean useCache)
            throws Exception {
        DnsOverTlsClient client = new DnsOverTlsClient(resolver.host().getHostAddress(), resolver.port(),
                PinnedCertificate.trustManagerFor(trusted.certificate().toPath()), useCache, null);
        clients.add(client);
        return client;
    }

    /** @param millis from sending the query to the answer */
    record Answer(DnsResponseCode code, boolean truncated, @Nullable InetAddress address, long millis) { }

    static Answer query(DnsUpstream upstream, String name) throws Exception {
        return query(upstream, name, 0);
    }

    /**
     * Asks {@code upstream} and returns its answer, having checked the callback ran exactly once: right away,
     * and again {@code settleMillis} later, so a second answer from a timer firing late is caught too.
     */
    static Answer query(DnsUpstream upstream, String name, long settleMillis) throws Exception {
        DefaultDnsQuery query = new DefaultDnsQuery(4242);
        query.addRecord(DnsSection.QUESTION, new DefaultDnsQuestion(name, DnsRecordType.A));
        CompletableFuture<Answer> answer = new CompletableFuture<>();
        AtomicInteger callbacks = new AtomicInteger();
        long start = System.nanoTime();
        upstream.query(query, response -> {
            try {
                callbacks.incrementAndGet();
                assertEquals(4242, response.id());
                InetAddress address = response.count(DnsSection.ANSWER) == 0 ? null : InetAddress.getByAddress(
                        ByteBufUtil.getBytes(response.<DnsRawRecord>recordAt(DnsSection.ANSWER, 0).content()));
                answer.complete(new Answer(response.code(), response.isTruncated(), address,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
            } catch (Throwable e) {
                answer.completeExceptionally(e);
            } finally {
                response.release();
            }
        });
        Answer result = answer.get(15, TimeUnit.SECONDS);
        assertEquals(1, callbacks.get());
        if (settleMillis > 0) {
            Thread.sleep(settleMillis);
            assertEquals(1, callbacks.get(), "answered more than once");
        }
        return result;
    }

    @Test
    void regularDnsResolvesOverUdp() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        PlainDnsClient client = plainClient(resolver, false);

        Answer answer = query(client, "example.org.");

        assertEquals(DnsResponseCode.NOERROR, answer.code());
        assertEquals(resolver.answerAddress(), answer.address());
        assertEquals(1, resolver.udpQueries.get());
        assertEquals(0, resolver.streamQueries.get(), "TCP is only for truncated answers");
    }

    @Test
    void truncatedUdpAnswerIsFetchedOverTcp() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        resolver.truncateUdp = true;
        PlainDnsClient client = plainClient(resolver, false);

        Answer answer = query(client, "big.example.org.");

        assertEquals(DnsResponseCode.NOERROR, answer.code());
        assertFalse(answer.truncated());
        assertEquals(resolver.answerAddress(), answer.address());
        assertEquals(1, resolver.udpQueries.get());
        assertEquals(1, resolver.streamQueries.get());
        assertEquals(List.of("big.example.org"), client.resolvedHosts().hostsFor(resolver.answerAddress()));
    }

    /**
     * The truncated answer arrives late in the UDP attempt. The TCP query must get a whole attempt of its own:
     * the UDP attempt's timer, due 200ms later, must neither send a second TCP query nor count as a failure.
     */
    @Test
    void lateTruncatedAnswerGivesTcpAFullAttempt() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        resolver.truncateUdp = true;
        resolver.udpAnswerDelayMillis = UpstreamDnsClient.QUERY_ATTEMPT_TIMEOUT_MILLIS - 200;
        // Still unanswered when the UDP attempt's timer would have fired
        resolver.streamAnswerDelayMillis = 400;
        PlainDnsClient client = plainClient(resolver, false);

        // Waits past the TCP attempt's own timer and the overall deadline: nothing more may happen
        Answer answer = query(client, "big.example.org.", UpstreamDnsClient.QUERY_ATTEMPT_TIMEOUT_MILLIS + 1500);

        assertEquals(DnsResponseCode.NOERROR, answer.code());
        assertEquals(resolver.answerAddress(), answer.address());
        assertEquals(1, resolver.udpQueries.get());
        assertEquals(1, resolver.streamQueries.get());
    }

    /** As above, on the last UDP attempt: its timer running out used to mean SERVFAIL while TCP was still waiting. */
    @Test
    void lateTruncatedAnswerOnTheLastAttemptStillGetsItsTcpAnswer() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        resolver.truncateUdp = true;
        resolver.udpQueriesToIgnore = UpstreamDnsClient.MAX_QUERY_RETRY_COUNT;
        // The last attempt starts at 2.4s and its truncated answer arrives at 3.4s. TCP's answer arrives at about
        // 3.75s: after the last UDP attempt's timer (3.6s), before the overall deadline (4s)
        resolver.udpAnswerDelayMillis = 1000;
        resolver.streamAnswerDelayMillis = 350;
        PlainDnsClient client = plainClient(resolver, false);

        // Waits past the overall deadline, which must not answer a second time
        Answer answer = query(client, "big.example.org.", 1500);

        assertEquals(DnsResponseCode.NOERROR, answer.code());
        assertEquals(resolver.answerAddress(), answer.address());
        assertEquals(UpstreamDnsClient.MAX_QUERY_RETRY_COUNT + 1, resolver.udpQueries.get());
        assertEquals(1, resolver.streamQueries.get());
    }

    @Test
    void servFailWhenTcpNeverAnswersAfterTruncation() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        resolver.truncateUdp = true;
        resolver.streamSilent = true;
        PlainDnsClient client = plainClient(resolver, true);

        // The last TCP attempt runs out just before the overall deadline, which must not answer a second time
        Answer answer = query(client, "big.example.org.", 1500);

        assertEquals(DnsResponseCode.SERVFAIL, answer.code());
        assertNull(answer.address());
        assertEquals(1, resolver.udpQueries.get(), "no going back to UDP");
        // The same number of attempts as any other query gets, and no more
        assertEquals(UpstreamDnsClient.MAX_QUERY_RETRY_COUNT + 1, resolver.streamQueries.get());
        assertTrue(answer.millis() <= UpstreamDnsClient.CALLBACK_EXPIRATION_TIMEOUT + 500, answer.millis() + "ms");
        assertEquals(List.of(), client.resolvedHosts().hostsFor(resolver.answerAddress()));
    }

    @Test
    void truncatedAnswerIsNotUsedWhenTcpFails() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        resolver.truncateUdp = true;
        resolver.closeStream();
        PlainDnsClient client = plainClient(resolver, true);

        Answer answer = query(client, "big.example.org.");

        assertEquals(DnsResponseCode.SERVFAIL, answer.code());
        assertNull(answer.address());
        assertEquals(1, resolver.udpQueries.get(), "once truncated, retries go over TCP");
    }

    @Test
    void regularDnsFailsWithoutFallbackWhenUpstreamIsSilent() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        resolver.silent = true;
        PlainDnsClient client = plainClient(resolver, false);

        Answer answer = query(client, "example.org.");

        assertEquals(DnsResponseCode.SERVFAIL, answer.code());
        assertNull(answer.address());
        assertEquals(UpstreamDnsClient.MAX_QUERY_RETRY_COUNT + 1, resolver.udpQueries.get());
        assertEquals(0, resolver.streamQueries.get());
        assertEquals(List.of(), client.resolvedHosts().hostsFor(resolver.answerAddress()));
    }

    @Test
    void regularDnsFailsWhenNothingListens() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        PlainDnsClient client = plainClient(resolver, false);
        resolver.close();

        assertEquals(DnsResponseCode.SERVFAIL, query(client, "example.org.").code());
    }

    @Test
    void regularDnsIgnoresAnswersFromAnotherPort() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        resolver.answerUdpFromAnotherPort = true;
        PlainDnsClient client = plainClient(resolver, false);

        Answer answer = query(client, "example.org.");

        assertEquals(DnsResponseCode.SERVFAIL, answer.code());
        assertNull(answer.address());
    }

    @Test
    void dnsOverTlsResolvesWithTheSuppliedCertificate() throws Exception {
        SelfSignedCertificate certificate = certificate();
        TestResolver resolver = tlsResolver(certificate, 10, 9, 8, 7);
        DnsOverTlsClient client = tlsClient(resolver, certificate, false);

        Answer answer = query(client, "example.org.");

        assertEquals(DnsResponseCode.NOERROR, answer.code());
        assertEquals(resolver.answerAddress(), answer.address());
        assertEquals(1, resolver.streamQueries.get());
        assertEquals(0, resolver.udpQueries.get());
    }

    @Test
    void dnsOverTlsRejectsAnotherCertificateWithoutFallingBackToPlainDns() throws Exception {
        TestResolver resolver = tlsResolver(certificate(), 10, 9, 8, 7);
        DnsOverTlsClient client = tlsClient(resolver, certificate(), true);

        Answer answer = query(client, "example.org.");

        assertEquals(DnsResponseCode.SERVFAIL, answer.code());
        assertNull(answer.address());
        assertEquals(0, resolver.streamQueries.get(), "no query may be sent on an untrusted connection");
        assertEquals(0, resolver.udpQueries.get(), "no fallback to plain DNS on the same server");
        assertEquals(List.of(), client.resolvedHosts().hostsFor(resolver.answerAddress()));
    }

    @Test
    void dnsOverTlsFailsWithoutFallbackWhenTheServerOnlySpeaksPlainDns() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        SelfSignedCertificate certificate = certificate();
        DnsOverTlsClient client = new DnsOverTlsClient(resolver.host().getHostAddress(), resolver.port(),
                PinnedCertificate.trustManagerFor(certificate.certificate().toPath()), false, null);
        clients.add(client);

        assertEquals(DnsResponseCode.SERVFAIL, query(client, "example.org.").code());
        assertEquals(0, resolver.udpQueries.get());
        assertEquals(0, resolver.streamQueries.get());
    }

    @Test
    void dnsOverTlsStopsTrustingTheCertificateOnceItExpires() throws Exception {
        SelfSignedCertificate certificate = certificate();
        TestResolver resolver = tlsResolver(certificate, 10, 9, 8, 7);
        java.util.concurrent.atomic.AtomicReference<java.util.Date> now =
                new java.util.concurrent.atomic.AtomicReference<>(new java.util.Date());
        DnsOverTlsClient client = new DnsOverTlsClient(resolver.host().getHostAddress(), resolver.port(),
                PinnedCertificate.trustManagerFor(certificate.certificate().toPath(), now::get), false, null);
        clients.add(client);
        assertEquals(DnsResponseCode.NOERROR, query(client, "before.example.org.").code());

        // The certificate expires while the server runs; the open connection goes away, as idle ones do
        now.set(new java.util.Date(certificate.cert().getNotAfter().getTime() + 1000));
        resolver.closeConnections();

        assertEquals(DnsResponseCode.SERVFAIL, query(client, "after.example.org.").code());
        assertEquals(1, resolver.streamQueries.get(), "nothing is sent once the certificate has expired");
        assertEquals(0, resolver.udpQueries.get());
    }

    void checkCacheAndResolvedHosts(DnsUpstream client, TestResolver resolver, AtomicInteger upstreamQueries)
            throws Exception {
        assertEquals(resolver.answerAddress(), query(client, "Cached.Example.org.").address());
        assertEquals(resolver.answerAddress(), query(client, "cached.example.org.").address());
        assertEquals(1, upstreamQueries.get(), "the second answer comes from the cache");
        assertEquals(resolver.answerAddress(), query(client, "other.example.org.").address());
        assertEquals(2, upstreamQueries.get());

        assertNotNull(client.resolvedHosts());
        assertEquals(List.of("other.example.org", "cached.example.org"),
                client.resolvedHosts().hostsFor(resolver.answerAddress()));
    }

    @Test
    void regularDnsCachesAndTracksResolvedHosts() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        checkCacheAndResolvedHosts(plainClient(resolver, true), resolver, resolver.udpQueries);
    }

    @Test
    void dnsOverTlsCachesAndTracksResolvedHosts() throws Exception {
        SelfSignedCertificate certificate = certificate();
        TestResolver resolver = tlsResolver(certificate, 10, 9, 8, 7);
        checkCacheAndResolvedHosts(tlsClient(resolver, certificate, true), resolver, resolver.streamQueries);
    }

    @Test
    void cacheCanBeTurnedOffForRegularDns() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        PlainDnsClient client = plainClient(resolver, false);
        query(client, "example.org.");
        query(client, "example.org.");
        assertEquals(2, resolver.udpQueries.get());
    }

    // ---- through a running DnsServer ----

    static int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    /** Asks the server on 127.0.0.1:{@code port} for {@code name} over UDP; returns the A record, or null on an error reply. */
    @Nullable
    static InetAddress dig(int port, String name) throws Exception {
        return dig(InetAddress.getByName("127.0.0.1"), port, name);
    }

    /** As {@link #dig(int, String)}, asking the server on {@code host}. */
    @Nullable
    static InetAddress dig(InetAddress host, int port, String name) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.writeBytes(new byte[] {0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0});
        for (String label : name.split("\\.")) {
            out.write(label.length());
            out.writeBytes(label.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }
        out.writeBytes(new byte[] {0, 0, 1, 0, 1});
        byte[] query = out.toByteArray();
        try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress(host, 0))) {
            socket.setSoTimeout(10_000);
            socket.send(new DatagramPacket(query, query.length, host, port));
            DatagramPacket reply = new DatagramPacket(new byte[1500], 1500);
            socket.receive(reply);
            byte[] data = reply.getData();
            int length = reply.getLength();
            assertEquals(0x12, data[0]);
            assertEquals(0x34, data[1]);
            int rcode = data[3] & 0xF;
            int answers = ((data[6] & 0xFF) << 8) | (data[7] & 0xFF);
            if (rcode != 0 || answers == 0) {
                return null;
            }
            // One A record and nothing after it: its address is the last 4 bytes
            return InetAddress.getByAddress(java.util.Arrays.copyOfRange(data, length - 4, length));
        }
    }

    @Test
    void serverRestartsWithADifferentUpstreamEachTime() throws Exception {
        TestResolver first = plainResolver(10, 0, 0, 1);
        SelfSignedCertificate certificate = certificate();
        TestResolver second = tlsResolver(certificate, 10, 0, 0, 2);
        TestResolver third = plainResolver(10, 0, 0, 3);
        int port = freePort();
        List<String> bind = List.of("127.0.0.1");

        ResolvedHostsHolder firstHosts;
        try (DnsServer server = DnsServer.start(bind, port,
                new PlainDnsClient(first.host(), first.port(), true), ClientAccess.defaults())) {
            assertEquals(first.answerAddress(), dig(port, "example.org"));
            firstHosts = new ResolvedHostsHolder(server);
            assertEquals(List.of("example.org"), firstHosts.hostsFor(first.answerAddress()));
        }

        try (DnsServer server = DnsServer.start(bind, port,
                new DnsOverTlsClient(second.host().getHostAddress(), second.port(),
                        PinnedCertificate.trustManagerFor(certificate.certificate().toPath()), true, null),
                ClientAccess.defaults())) {
            // Not the first upstream's cached answer: the cache belongs to the upstream and went away with it
            assertEquals(second.answerAddress(), dig(port, "example.org"));
            assertEquals(List.of(), new ResolvedHostsHolder(server).hostsFor(first.answerAddress()));
        }

        try (DnsServer ignored = DnsServer.start(bind, port,
                new PlainDnsClient(third.host(), third.port(), true), ClientAccess.defaults())) {
            assertEquals(third.answerAddress(), dig(port, "example.org"));
        }

        assertEquals(1, first.udpQueries.get());
        assertEquals(1, second.streamQueries.get());
        assertEquals(1, third.udpQueries.get());
        // Nothing is left listening
        new DatagramSocket(new InetSocketAddress("127.0.0.1", port)).close();
        new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).close();
    }

    /** Keeps the test readable where the server's hosts are known to be tracked. */
    record ResolvedHostsHolder(DnsServer server) {
        List<String> hostsFor(InetAddress address) {
            return assertNotNullHosts(server).hostsFor(address);
        }

        private static com.flower.net.dns.dotclient.ResolvedHosts assertNotNullHosts(DnsServer server) {
            com.flower.net.dns.dotclient.ResolvedHosts hosts = server.resolvedHosts();
            assertNotNull(hosts);
            return hosts;
        }
    }

    @Test
    void serverAnswersServFailAndKeepsRunningWhenTheUpstreamRejectsUs() throws Exception {
        TestResolver resolver = tlsResolver(certificate(), 10, 9, 8, 7);
        SelfSignedCertificate other = certificate();
        int port = freePort();
        try (DnsServer ignored = DnsServer.start(List.of("127.0.0.1"), port,
                new DnsOverTlsClient(resolver.host().getHostAddress(), resolver.port(),
                        PinnedCertificate.trustManagerFor(other.certificate().toPath()), true, null),
                ClientAccess.defaults())) {
            assertNull(dig(port, "example.org"));
            assertNull(dig(port, "example.org"), "a failure isn't cached as an answer, and isn't retried elsewhere");
            assertEquals(0, resolver.udpQueries.get());
            assertEquals(0, resolver.streamQueries.get());
        }
    }

    @Test
    void failedStartShutsTheUpstreamDown() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        PlainDnsClient client = new PlainDnsClient(resolver.host(), resolver.port(), true);
        try (DatagramSocket taken = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            assertThrows(java.net.BindException.class, () -> DnsServer.start(List.of("127.0.0.1"),
                    taken.getLocalPort(), client, ClientAccess.defaults()));
        }
        assertTrue(client.isShutDown(), "the server owns the upstream, also when it fails to start");
    }
}
