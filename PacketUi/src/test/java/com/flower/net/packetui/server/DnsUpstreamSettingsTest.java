package com.flower.net.packetui.server;

import com.flower.net.packetui.server.DnsUpstreamSettings.Protocol;
import com.flower.net.packetui.server.DnsUpstreamSettings.Upstream;
import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.prefs.Preferences;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DnsUpstreamSettingsTest {
    @TempDir Path dir;
    final List<SelfSignedCertificate> certificates = new ArrayList<>();
    final List<Preferences> nodes = new ArrayList<>();

    @AfterEach
    void tearDown() throws Exception {
        certificates.forEach(SelfSignedCertificate::delete);
        for (Preferences node : nodes) {
            node.removeNode();
        }
        if (!nodes.isEmpty()) {
            // Otherwise the nodes linger in the user's preferences until the JVM exits
            Preferences.userRoot().flush();
        }
    }

    String certificateFile() throws Exception {
        SelfSignedCertificate certificate = new SelfSignedCertificate();
        certificates.add(certificate);
        return certificate.certificate().getPath();
    }

    static DnsUpstreamSettings plain(String server) {
        return new DnsUpstreamSettings(true, server, Protocol.PLAIN, "");
    }

    static String rejection(DnsUpstreamSettings settings) {
        return assertThrows(IllegalArgumentException.class, settings::validate).getMessage();
    }

    static void assertContains(String expected, String message) {
        assertTrue(message.contains(expected), message);
    }

    @Test
    void defaultIsTheBuiltInUpstream() {
        assertFalse(DnsUpstreamSettings.DEFAULT.custom());
        assertEquals(Protocol.PLAIN, DnsUpstreamSettings.DEFAULT.protocol());
        assertNull(DnsUpstreamSettings.DEFAULT.validate());
    }

    @Test
    void fieldsAreIgnoredUnlessCustomIsChecked() {
        // Leftovers in disabled fields must neither block the start nor change the upstream
        assertNull(new DnsUpstreamSettings(false, "not an address", Protocol.TLS, "/no/such/file.pem").validate());
        assertNull(new DnsUpstreamSettings(false, "127.0.0.1", Protocol.PLAIN, "").validate());
    }

    @Test
    void acceptsIpv4AndIpv6Literals() throws Exception {
        Upstream v4 = plain(" 192.168.1.1 ").validate();
        assertEquals(InetAddress.getByName("192.168.1.1"), v4.address());
        assertEquals(Protocol.PLAIN, v4.protocol());
        assertNull(v4.trustManager());
        assertEquals("192.168.1.1 port 53 (Regular DNS)", v4.toString());

        assertEquals(InetAddress.getByName("2001:db8::1"), plain("2001:db8::1").validate().address());
        assertEquals(InetAddress.getByName("2606:4700:4700::1111"),
                plain("2606:4700:4700:0:0:0:0:1111").validate().address());
        assertEquals(InetAddress.getByName("9.9.9.9"), plain("9.9.9.9").validate().address());
    }

    @Test
    void rejectsEmptyAddress() {
        assertContains("empty", rejection(plain("")));
        assertContains("empty", rejection(plain("   ")));
        assertContains("empty", rejection(new DnsUpstreamSettings(true, "", Protocol.TLS, "/some/cert.pem")));
    }

    @Test
    void rejectsMalformedAddressesAndHostNames() {
        for (String server : List.of("dns.example.com", "localhost", "192.168.1", "192.168.1.256", "1.2.3.4.5",
                "192.168.1.1:53", "192.168.1.1/24", "[2001:db8::1]:53", "2001:db8:::1", "12345::1", "1", "a b",
                "192.168.1.1, 8.8.8.8")) {
            assertContains("Not an IPv4 or IPv6 address", rejection(plain(server)));
        }
    }

    @Test
    void rejectsAddressesThatAreNotAServer() {
        for (String server : List.of("0.0.0.0", "::", "224.0.0.251", "ff02::fb", "255.255.255.255")) {
            assertContains("isn't the address of a server", rejection(plain(server)));
        }
    }

    @Test
    void rejectsRegularDnsToThisMachineWhichWouldLoop() {
        // 127.0.0.1:53 and [::1]:53 are redirected to our own DNS server by nf-iptables.sh
        for (String server : List.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "127.0.0.53", "::ffff:127.0.0.1")) {
            assertContains("asking itself", rejection(plain(server)));
        }
    }

    @Test
    void dnsOverTlsNeedsACertificate() {
        assertContains("needs the server's certificate",
                rejection(new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS, "")));
        assertContains("needs the server's certificate",
                rejection(new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS, "  ")));
    }

    @Test
    void dnsOverTlsRejectsUnusableCertificates() throws Exception {
        assertContains("not found", rejection(new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS,
                dir.resolve("missing.pem").toString())));
        assertContains("Not a PEM certificate", rejection(new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS,
                Files.writeString(dir.resolve("junk.pem"), "junk").toString())));

        Date now = new Date();
        SelfSignedCertificate expired = new SelfSignedCertificate("localhost",
                new Date(now.getTime() - TimeUnit.DAYS.toMillis(30)),
                new Date(now.getTime() - TimeUnit.DAYS.toMillis(1)));
        certificates.add(expired);
        assertContains("expired on", rejection(new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS,
                expired.certificate().getPath())));
    }

    @Test
    void dnsOverTlsUsesTheSuppliedCertificate() throws Exception {
        Upstream upstream = new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS, certificateFile()).validate();
        assertEquals(Protocol.TLS, upstream.protocol());
        assertNotNull(upstream.trustManager());
        assertEquals("192.168.1.1 port 853 (DNS over TLS)", upstream.toString());
    }

    @Test
    void regularDnsIgnoresTheCertificateField() {
        Upstream upstream = new DnsUpstreamSettings(true, "192.168.1.1", Protocol.PLAIN, "/no/such/file.pem")
                .validate();
        assertNull(upstream.trustManager());
    }

    @Test
    void dnsOverTlsIsNeverStartedWithoutACertificate() {
        Upstream upstream = new Upstream(InetAddress.getLoopbackAddress(), Protocol.TLS, null);
        assertThrows(IllegalStateException.class, () -> upstream.newClient(853, true));
    }

    @Test
    void ports() {
        assertEquals(53, Protocol.PLAIN.port());
        assertEquals(853, Protocol.TLS.port());
    }

    Preferences node() {
        Preferences node = Preferences.userRoot().node("packetUiTest-" + UUID.randomUUID());
        nodes.add(node);
        return node;
    }

    @Test
    void nothingSavedMeansDefault() {
        assertEquals(DnsUpstreamSettings.DEFAULT, DnsUpstreamSettings.load(node()));
    }

    @Test
    void savedSettingsAreLoadedBack() {
        Preferences node = node();
        DnsUpstreamSettings settings = new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS, "/etc/dns.pem");
        settings.save(node);
        assertEquals(settings, DnsUpstreamSettings.load(node));

        DnsUpstreamSettings.DEFAULT.save(node);
        assertEquals(DnsUpstreamSettings.DEFAULT, DnsUpstreamSettings.load(node));
    }

    @Test
    void unknownSavedProtocolIsNotReplacedByRegularDns() {
        Preferences node = node();
        new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS, "/etc/dns.pem").save(node);
        node.put(DnsUpstreamSettings.PROTOCOL_PREF, "DNS_OVER_QUIC");

        DnsUpstreamSettings loaded = DnsUpstreamSettings.load(node);
        assertTrue(loaded.custom());
        assertNull(loaded.protocol());
        assertContains("No DNS protocol is selected", rejection(loaded));
    }

    @Test
    void missingSavedProtocolIsNotReplacedByRegularDnsForACustomUpstream() {
        Preferences node = node();
        new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS, "/etc/dns.pem").save(node);
        node.remove(DnsUpstreamSettings.PROTOCOL_PREF);

        DnsUpstreamSettings loaded = DnsUpstreamSettings.load(node);
        assertNull(loaded.protocol());
        assertContains("No DNS protocol is selected", rejection(loaded));
    }

    @Test
    void unsetProtocolSurvivesSaving() {
        Preferences node = node();
        new DnsUpstreamSettings(true, "192.168.1.1", Protocol.TLS, "").save(node);
        new DnsUpstreamSettings(true, "192.168.1.1", null, "").save(node);
        assertNull(DnsUpstreamSettings.load(node).protocol());
    }

    @Test
    void unknownSavedProtocolDoesNotBlockTheBuiltInUpstream() {
        Preferences node = node();
        DnsUpstreamSettings.DEFAULT.save(node);
        node.put(DnsUpstreamSettings.PROTOCOL_PREF, "DNS_OVER_QUIC");

        DnsUpstreamSettings loaded = DnsUpstreamSettings.load(node);
        // Shown as unselected, so checking "Use custom DNS" later still requires a choice
        assertNull(loaded.protocol());
        assertNull(loaded.validate());
    }
}
