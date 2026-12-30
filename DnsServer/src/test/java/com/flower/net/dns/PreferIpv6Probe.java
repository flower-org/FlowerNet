package com.flower.net.dns;

import com.flower.net.dns.CustomUpstreamTest.Answer;
import com.flower.net.dns.dotclient.DnsOverTlsClient;
import com.flower.net.dns.plainclient.PlainDnsClient;
import io.netty.handler.codec.dns.DnsResponseCode;
import io.netty.handler.ssl.util.SelfSignedCertificate;

import java.net.Inet6Address;
import java.net.InetAddress;

import static com.flower.net.dns.CustomUpstreamTest.query;
import static io.netty.util.NetUtil.LOCALHOST4;

/**
 * Run by {@link Ipv6UpstreamTest} in a JVM started with {@code -Djava.net.preferIPv6Addresses=true}: resolves
 * through IPv4 upstreams on 127.0.0.1, over UDP, over TCP after truncation, and over TLS. Prints {@link #PASSED}
 * and exits 0 if all of them answer; otherwise fails with what went wrong. Exits {@link #PREFERENCE_NOT_IN_EFFECT}
 * without resolving anything if the JVM doesn't prefer IPv6 after all, such as when the IPv4-only stack is
 * forced ({@code -Djava.net.preferIPv4Stack=true}, perhaps through {@code JAVA_TOOL_OPTIONS}).
 */
final class PreferIpv6Probe {
    static final String PASSED = "prefer-ipv6 probe passed";
    /** The exit code when IPv6 isn't preferred in the probe's JVM, so there is nothing to test. */
    static final int PREFERENCE_NOT_IN_EFFECT = 3;

    private PreferIpv6Probe() { }

    public static void main(String[] args) throws Exception {
        if (!(InetAddress.getLoopbackAddress() instanceof Inet6Address)) {
            System.out.println("IPv6 is not preferred in this JVM: loopback is " + InetAddress.getLoopbackAddress()
                    + ", java.net.preferIPv4Stack=" + System.getProperty("java.net.preferIPv4Stack"));
            System.out.flush();
            System.exit(PREFERENCE_NOT_IN_EFFECT);
        }
        try {
            run();
        } catch (Throwable e) {
            e.printStackTrace(System.out);
            System.out.flush();
            System.exit(1);
        }
        System.out.println(PASSED);
        System.out.flush();
        System.exit(0);
    }

    private static void run() throws Exception {
        try (TestResolver resolver = TestResolver.plain(10, 4, 0, 1)) {
            check(resolver.host().equals(LOCALHOST4), "resolver isn't on 127.0.0.1: " + resolver.host());
            PlainDnsClient client = new PlainDnsClient(resolver.host(), resolver.port(), false);
            try {
                expect(resolver, query(client, "example.org."), "regular DNS over UDP");
                check(resolver.udpQueries.get() == 1 && resolver.streamQueries.get() == 0,
                        "UDP: queries udp=" + resolver.udpQueries + " stream=" + resolver.streamQueries);

                resolver.truncateUdp = true;
                expect(resolver, query(client, "big.example.org."), "TCP after a truncated answer");
                check(resolver.udpQueries.get() == 2 && resolver.streamQueries.get() == 1,
                        "TCP: queries udp=" + resolver.udpQueries + " stream=" + resolver.streamQueries);
            } finally {
                client.shutdown();
            }
        }

        SelfSignedCertificate certificate = new SelfSignedCertificate();
        try (TestResolver resolver = TestResolver.tls(certificate, 10, 4, 0, 2)) {
            DnsOverTlsClient client = new DnsOverTlsClient(resolver.host().getHostAddress(), resolver.port(),
                    PinnedCertificate.trustManagerFor(certificate.certificate().toPath()), false, null);
            try {
                expect(resolver, query(client, "example.org."), "DNS over TLS");
            } finally {
                client.shutdown();
            }
        } finally {
            certificate.delete();
        }
    }

    private static void expect(TestResolver resolver, Answer answer, String what) throws Exception {
        check(DnsResponseCode.NOERROR.equals(answer.code()), what + ": " + answer.code());
        check(resolver.answerAddress().equals(answer.address()), what + ": answered " + answer.address());
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
