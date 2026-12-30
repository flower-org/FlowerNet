package com.flower.net.packetui.server;

import com.flower.net.dns.DnsServer;
import com.flower.net.dns.DnsUpstream;
import com.flower.net.dns.PinnedCertificate;
import com.flower.net.dns.dotclient.DnsOverTlsClient;
import com.flower.net.dns.plainclient.PlainDnsClient;
import io.netty.util.NetUtil;

import javax.annotation.Nullable;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManagerFactory;
import java.net.BindException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.prefs.Preferences;

/**
 * Which resolver PacketUi's DNS server forwards to, as entered in the Server form. Unless {@link #custom} is set
 * the other fields are ignored and the built-in upstream is used: 1.1.1.1 over TLS with the bundled certificate.
 * There's never a fallback from one upstream to another.
 *
 * @param protocol null if none is chosen, or the saved one isn't recognized: a custom upstream then can't start.
 *                 It's never guessed, since guessing regular DNS would silently drop the encryption.
 */
public record DnsUpstreamSettings(boolean custom, String server, @Nullable Protocol protocol,
                                  String certificatePath) {
    public enum Protocol {
        PLAIN("Regular DNS", 53),
        TLS("DNS over TLS", 853);

        private final String label;
        private final int port;

        Protocol(String label, int port) {
            this.label = label;
            this.port = port;
        }

        public int port() {
            return port;
        }

        /** Shown in the protocol selector. */
        @Override
        public String toString() {
            return label;
        }
    }

    static final String CUSTOM_PREF = "packetUiDnsCustomPref";
    static final String SERVER_PREF = "packetUiDnsServerPref";
    static final String PROTOCOL_PREF = "packetUiDnsProtocolPref";
    static final String CERTIFICATE_PREF = "packetUiDnsCertificatePref";

    public static final DnsUpstreamSettings DEFAULT = new DnsUpstreamSettings(false, "", Protocol.PLAIN, "");

    public static DnsUpstreamSettings load(Preferences preferences) {
        boolean custom = preferences.getBoolean(CUSTOM_PREF, DEFAULT.custom());
        return new DnsUpstreamSettings(custom,
                preferences.get(SERVER_PREF, DEFAULT.server()),
                loadProtocol(preferences.get(PROTOCOL_PREF, null), custom),
                preferences.get(CERTIFICATE_PREF, DEFAULT.certificatePath()));
    }

    /**
     * The default protocol only where nothing was ever chosen: no saved protocol and no custom upstream in use.
     * Anything else that isn't a known protocol is left unset, for the user to choose again.
     */
    @Nullable
    static Protocol loadProtocol(@Nullable String saved, boolean custom) {
        if (saved == null) {
            return custom ? null : DEFAULT.protocol();
        }
        try {
            return Protocol.valueOf(saved);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public void save(Preferences preferences) {
        preferences.putBoolean(CUSTOM_PREF, custom);
        preferences.put(SERVER_PREF, server);
        if (protocol == null) {
            preferences.remove(PROTOCOL_PREF);
        } else {
            preferences.put(PROTOCOL_PREF, protocol.name());
        }
        preferences.put(CERTIFICATE_PREF, certificatePath);
    }

    /** A checked upstream, ready to start; {@code trustManager} is set exactly for {@link Protocol#TLS}. */
    public record Upstream(InetAddress address, Protocol protocol, @Nullable TrustManagerFactory trustManager) {
        /** Creates the client for this upstream on {@code port}; the caller owns it. */
        DnsUpstream newClient(int port, boolean useCache) throws SSLException, InterruptedException {
            if (protocol == Protocol.TLS) {
                if (trustManager == null) {
                    // Never the system's trust store, never an unverified connection
                    throw new IllegalStateException("DNS over TLS without a certificate to trust");
                }
                return new DnsOverTlsClient(address.getHostAddress(), port, trustManager, useCache, null);
            }
            return new PlainDnsClient(address, port, useCache);
        }

        @Override
        public String toString() {
            return address.getHostAddress() + " port " + protocol.port() + " (" + protocol + ")";
        }
    }

    /**
     * Checks these settings, reading the certificate if one is needed.
     * @return the custom upstream to use, or null for the built-in one
     * @throws IllegalArgumentException with a message for the user if a custom upstream is set but can't be used
     */
    @Nullable
    public Upstream validate() {
        if (!custom) {
            return null;
        }
        Protocol protocol = this.protocol;
        if (protocol == null) {
            throw new IllegalArgumentException("No DNS protocol is selected (the saved one is missing or not"
                    + " recognized). Choose Regular DNS or DNS over TLS.");
        }
        InetAddress address = parseAddress(server, protocol);
        if (protocol == Protocol.PLAIN) {
            return new Upstream(address, protocol, null);
        }
        String pathText = certificatePath.trim();
        if (pathText.isEmpty()) {
            throw new IllegalArgumentException(
                    "DNS over TLS needs the server's certificate (a PEM file): it's the only one that will be trusted.");
        }
        Path path;
        try {
            path = Path.of(pathText);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("Invalid certificate path: " + pathText, e);
        }
        return new Upstream(address, protocol, PinnedCertificate.trustManagerFor(path));
    }

    /** Accepts IPv4 and IPv6 literals only: a host name would need the very resolver being configured. */
    static InetAddress parseAddress(String text, Protocol protocol) {
        String literal = text.trim();
        if (literal.isEmpty()) {
            throw new IllegalArgumentException("DNS server address is empty.");
        }
        if (!NetUtil.isValidIpV4Address(literal) && !NetUtil.isValidIpV6Address(literal)) {
            throw new IllegalArgumentException("Not an IPv4 or IPv6 address: " + literal
                    + "\nEnter the address alone, such as 192.168.1.1 or 2001:db8::1, without a port or host name.");
        }
        InetAddress address;
        try {
            // A literal, so nothing is looked up
            address = InetAddress.getByName(literal);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Not an IPv4 or IPv6 address: " + literal, e);
        }
        if (address.isAnyLocalAddress() || address.isMulticastAddress()
                || literal.equals("255.255.255.255")) {
            throw new IllegalArgumentException(literal + " isn't the address of a server.");
        }
        // nf-iptables.sh redirects 127.0.0.1:53 and [::1]:53 to this DNS server, so it would be asking itself.
        // Other loopback addresses aren't redirected today, but nothing useful listens there either
        if (protocol == Protocol.PLAIN && address.isLoopbackAddress()) {
            throw new IllegalArgumentException(literal + " is this machine: regular DNS sent there is redirected back"
                    + " to PacketUi's own DNS server, which would be asking itself.");
        }
        return address;
    }

    /**
     * Starts the DNS server on {@code listenPort}, forwarding to {@code upstream}, or to the built-in upstream if
     * it's null. Either it returns a running server, or nothing is left running.
     */
    public static DnsServer start(@Nullable Upstream upstream, int listenPort, boolean useCache)
            throws SSLException, InterruptedException, BindException {
        if (upstream == null) {
            return DnsServer.start(listenPort, useCache);
        }
        // The server shuts the client down if it fails to start
        return DnsServer.start(listenPort, upstream.newClient(upstream.protocol().port(), useCache));
    }
}
