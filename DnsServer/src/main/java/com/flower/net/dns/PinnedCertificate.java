package com.flower.net.dns;

import io.netty.handler.ssl.util.SimpleTrustManagerFactory;

import javax.annotation.Nullable;
import javax.net.ssl.ManagerFactoryParameters;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Date;
import java.util.function.Supplier;

/**
 * Loads the certificate a user supplies for their own DNS over TLS server and pins it: a connection is trusted only
 * if the server presents exactly that certificate, and only while the certificate is within its validity period.
 * No chain is built, so the system's trusted authorities are never consulted, and a certificate merely issued by
 * the supplied one is not accepted. For that reason a CA certificate is refused: it could only ever vouch for
 * other certificates.
 */
public final class PinnedCertificate {
    /** Far more than any certificate; keeps a wrong file (a disk image, a device) from being read into memory. */
    static final long MAX_FILE_BYTES = 1 << 20;
    static final String PEM_HEADER = "-----BEGIN CERTIFICATE-----";

    private PinnedCertificate() {
    }

    /**
     * Returns a trust manager that accepts only a server presenting the certificate in {@code file}.
     * @throws IllegalArgumentException with a message for the user, if the file is missing or unreadable, isn't
     *         one PEM certificate, or the certificate is a CA certificate, expired or not valid yet
     */
    public static TrustManagerFactory trustManagerFor(Path file) {
        return trustManagerFor(file, Date::new);
    }

    /** @param clock the current time, asked when the file is loaded and again at every handshake */
    static TrustManagerFactory trustManagerFor(Path file, Supplier<Date> clock) {
        X509Certificate certificate = check(file, read(file), clock.get());
        return new PinnedTrustManagerFactory(new ExactMatchTrustManager(certificate, clock));
    }

    /** Trusts a server only if the certificate it presents is byte for byte the pinned one, and currently valid. */
    static final class ExactMatchTrustManager extends X509ExtendedTrustManager {
        private final X509Certificate pinned;
        private final byte[] pinnedEncoded;
        private final Supplier<Date> clock;

        ExactMatchTrustManager(X509Certificate pinned, Supplier<Date> clock) {
            this.pinned = pinned;
            this.clock = clock;
            try {
                this.pinnedEncoded = pinned.getEncoded();
            } catch (CertificateEncodingException e) {
                throw new IllegalArgumentException("Can't encode the certificate: " + e.getMessage(), e);
            }
        }

        private void check(@Nullable X509Certificate[] chain) throws CertificateException {
            if (chain == null || chain.length == 0) {
                throw new CertificateException("The DNS server presented no certificate");
            }
            // Only the server's own certificate counts; whatever else it sends along is ignored.
            // The handshake itself proves the server holds this certificate's private key
            if (!MessageDigest.isEqual(pinnedEncoded, chain[0].getEncoded())) {
                throw new CertificateException("The DNS server's certificate (" + chain[0].getSubjectX500Principal()
                        + ") isn't the one supplied for it (" + pinned.getSubjectX500Principal() + ")");
            }
            pinned.checkValidity(clock.get());
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            check(chain);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            check(chain);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            check(chain);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("Not for authenticating clients");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            throw new CertificateException("Not for authenticating clients");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            throw new CertificateException("Not for authenticating clients");
        }

        /** No authorities: nothing is trusted for having been issued by someone. */
        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    private static final class PinnedTrustManagerFactory extends SimpleTrustManagerFactory {
        private final TrustManager trustManager;

        PinnedTrustManagerFactory(TrustManager trustManager) {
            this.trustManager = trustManager;
        }

        @Override
        protected void engineInit(KeyStore keyStore) {
        }

        @Override
        protected void engineInit(ManagerFactoryParameters managerFactoryParameters) {
        }

        @Override
        protected TrustManager[] engineGetTrustManagers() {
            return new TrustManager[] {trustManager};
        }
    }

    private static byte[] read(Path file) {
        if (!Files.exists(file)) {
            throw new IllegalArgumentException("Certificate file not found: " + file);
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Not a file: " + file);
        }
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                throw new IllegalArgumentException("Too large to be a certificate: " + file);
            }
            return Files.readAllBytes(file);
        } catch (IOException | SecurityException e) {
            throw new IllegalArgumentException("Can't read certificate file " + file + ": " + e, e);
        }
    }

    /** Returns the file's certificate, having checked it's the only one, not a CA's, and valid at {@code now}. */
    static X509Certificate check(Path file, byte[] pem, Date now) {
        // CertificateFactory also reads binary (DER) certificates; only PEM is accepted here
        if (!new String(pem, StandardCharsets.ISO_8859_1).contains(PEM_HEADER)) {
            throw new IllegalArgumentException("Not a PEM certificate (no \"" + PEM_HEADER + "\" line): " + file);
        }
        Collection<? extends Certificate> certificates;
        try {
            certificates = CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(pem));
        } catch (CertificateException e) {
            throw new IllegalArgumentException("Malformed certificate in " + file + ": " + e.getMessage(), e);
        }
        if (certificates.size() != 1) {
            throw new IllegalArgumentException("Expected exactly one certificate in " + file + ", found "
                    + certificates.size());
        }
        X509Certificate certificate = (X509Certificate) certificates.iterator().next();
        if (certificate.getBasicConstraints() != -1) {
            throw new IllegalArgumentException("The certificate in " + file + " is a CA certificate ("
                    + certificate.getSubjectX500Principal() + "). Supply the DNS server's own certificate instead:"
                    + " only a server presenting exactly the supplied certificate is trusted.");
        }
        try {
            certificate.checkValidity(now);
        } catch (CertificateExpiredException e) {
            throw new IllegalArgumentException("The certificate in " + file + " expired on "
                    + certificate.getNotAfter(), e);
        } catch (CertificateNotYetValidException e) {
            throw new IllegalArgumentException("The certificate in " + file + " isn't valid until "
                    + certificate.getNotBefore(), e);
        }
        return certificate;
    }
}
