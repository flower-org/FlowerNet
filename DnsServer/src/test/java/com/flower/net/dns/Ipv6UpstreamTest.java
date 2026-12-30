package com.flower.net.dns;

import com.flower.net.dns.CustomUpstreamTest.Answer;
import com.flower.net.dns.dotclient.DnsOverTlsClient;
import com.flower.net.dns.plainclient.PlainDnsClient;
import io.netty.handler.codec.dns.DnsResponseCode;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet6Address;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.flower.net.dns.CustomUpstreamTest.dig;
import static com.flower.net.dns.CustomUpstreamTest.query;
import static io.netty.util.NetUtil.LOCALHOST6;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Upstreams over IPv6, against resolvers on ::1 (skipped where traffic over ::1 doesn't flow), and IPv4 upstreams
 * in a JVM that prefers IPv6 addresses (always run).
 */
@Timeout(90)
class Ipv6UpstreamTest {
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

    /** Checked once: see {@link #checkIpv6Loopback()}. */
    private static final boolean IPV6_LOOPBACK_WORKS = checkIpv6Loopback();

    /**
     * Whether traffic actually flows over ::1, UDP and TCP. Binding isn't enough: some hosts let sockets bind
     * ::1 and then drop everything sent to it, and some have IPv6 turned off altogether.
     */
    private static boolean checkIpv6Loopback() {
        try (DatagramSocket receiver = new DatagramSocket(new InetSocketAddress(LOCALHOST6, 0));
             DatagramSocket sender = new DatagramSocket(new InetSocketAddress(LOCALHOST6, 0));
             ServerSocket listener = new ServerSocket(0, 1, LOCALHOST6);
             Socket connection = new Socket()) {
            receiver.setSoTimeout(2_000);
            sender.send(new DatagramPacket(new byte[] {1}, 1, LOCALHOST6, receiver.getLocalPort()));
            receiver.receive(new DatagramPacket(new byte[1], 1));
            connection.connect(new InetSocketAddress(LOCALHOST6, listener.getLocalPort()), 2_000);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static void assumeIpv6Loopback() {
        assumeTrue(IPV6_LOOPBACK_WORKS, "no working IPv6 loopback (::1) here");
    }

    TestResolver plainResolver(int... address) throws Exception {
        assumeIpv6Loopback();
        TestResolver resolver = TestResolver.plainOn(LOCALHOST6, address);
        resources.add(resolver);
        return resolver;
    }

    PlainDnsClient plainClient(TestResolver resolver, boolean useCache) throws Exception {
        PlainDnsClient client = new PlainDnsClient(resolver.host(), resolver.port(), useCache);
        clients.add(client);
        return client;
    }

    @Test
    void resolverListensOnTheAddressItReports() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        assertInstanceOf(Inet6Address.class, resolver.host());
        assertTrue(resolver.host().isLoopbackAddress());
    }

    @Test
    void regularDnsResolvesOverUdpOnIpv6() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        PlainDnsClient client = plainClient(resolver, false);

        Answer answer = query(client, "example.org.");

        assertEquals(DnsResponseCode.NOERROR, answer.code());
        assertEquals(resolver.answerAddress(), answer.address());
        assertEquals(1, resolver.udpQueries.get());
        assertEquals(0, resolver.streamQueries.get());
    }

    @Test
    void truncatedAnswerIsFetchedOverTcpOnIpv6() throws Exception {
        TestResolver resolver = plainResolver(10, 1, 2, 3);
        resolver.truncateUdp = true;
        PlainDnsClient client = plainClient(resolver, false);

        Answer answer = query(client, "big.example.org.", 1500);

        assertEquals(DnsResponseCode.NOERROR, answer.code());
        assertFalse(answer.truncated());
        assertEquals(resolver.answerAddress(), answer.address());
        assertEquals(1, resolver.udpQueries.get());
        assertEquals(1, resolver.streamQueries.get());
    }

    @Test
    void dnsOverTlsResolvesOnIpv6() throws Exception {
        assumeIpv6Loopback();
        SelfSignedCertificate certificate = new SelfSignedCertificate();
        certificates.add(certificate);
        TestResolver resolver = TestResolver.tlsOn(LOCALHOST6, certificate, 10, 9, 8, 7);
        resources.add(resolver);
        DnsOverTlsClient client = new DnsOverTlsClient(resolver.host().getHostAddress(), resolver.port(),
                PinnedCertificate.trustManagerFor(certificate.certificate().toPath()), false, null);
        clients.add(client);

        Answer answer = query(client, "example.org.");

        assertEquals(DnsResponseCode.NOERROR, answer.code());
        assertEquals(resolver.answerAddress(), answer.address());
        assertEquals(0, resolver.udpQueries.get());
        assertEquals(1, resolver.streamQueries.get());
    }

    /** The whole path on IPv6: a client asks the local listener on ::1, which asks an upstream on ::1. */
    @Test
    void serverOnIpv6ResolvesThroughAnIpv6Upstream() throws Exception {
        TestResolver resolver = plainResolver(10, 0, 0, 6);
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, LOCALHOST6)) {
            port = socket.getLocalPort();
        }
        try (DnsServer ignored = DnsServer.start(List.of(LOCALHOST6.getHostAddress()), port,
                new PlainDnsClient(resolver.host(), resolver.port(), true), ClientAccess.defaults())) {
            assertEquals(resolver.answerAddress(), dig(LOCALHOST6, port, "example.org"));
        }
        assertEquals(1, resolver.udpQueries.get());
    }

    /**
     * {@code java.net.preferIPv6Addresses} is read once per JVM, so {@link PreferIpv6Probe} runs in a JVM of its
     * own with it set. There, the wildcard and loopback addresses Java picks by default are IPv6 ones, which IPv4
     * sockets can't bind. Skipped only when the preference can't take effect there (the IPv4-only stack forced,
     * perhaps through {@code JAVA_TOOL_OPTIONS}); a failure to resolve fails.
     */
    @Test
    void ipv4UpstreamsWorkInAJvmThatPrefersIpv6() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-Djava.net.preferIPv6Addresses=true",
                "-cp", System.getProperty("java.class.path"), PreferIpv6Probe.class.getName())
                .redirectErrorStream(true)
                .start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            try {
                process.getInputStream().transferTo(output);
            } catch (java.io.IOException ignored) {
                // The process went away; its exit code tells
            }
        });
        reader.start();
        boolean exited = process.waitFor(75, TimeUnit.SECONDS);
        if (!exited) {
            process.destroyForcibly();
        }
        reader.join(5_000);
        String log = output.toString(StandardCharsets.UTF_8);
        assertTrue(exited, "probe timed out:\n" + log);
        // Only this skips: any other failure, a resolution failure included, fails the test
        assumeTrue(process.exitValue() != PreferIpv6Probe.PREFERENCE_NOT_IN_EFFECT,
                "IPv6 preference can't take effect in this JVM configuration:\n" + log);
        assertEquals(0, process.exitValue(), "probe failed:\n" + log);
        assertTrue(log.contains(PreferIpv6Probe.PASSED), log);
    }
}
