package com.flower.net.dns;

import io.netty.handler.ssl.util.SelfSignedCertificate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PinnedCertificateTest {
    @TempDir Path dir;
    final List<SelfSignedCertificate> certificates = new ArrayList<>();

    @AfterEach
    void tearDown() {
        certificates.forEach(SelfSignedCertificate::delete);
    }

    SelfSignedCertificate certificate() throws Exception {
        SelfSignedCertificate certificate = new SelfSignedCertificate();
        certificates.add(certificate);
        return certificate;
    }

    static String rejection(Path file) {
        return assertThrows(IllegalArgumentException.class, () -> PinnedCertificate.trustManagerFor(file))
                .getMessage();
    }

    static void assertContains(String expected, String message) {
        assertTrue(message.contains(expected), message);
    }

    static X509TrustManager trustManager(TrustManagerFactory factory) {
        TrustManager[] trustManagers = factory.getTrustManagers();
        assertEquals(1, trustManagers.length);
        return (X509TrustManager) trustManagers[0];
    }

    @Test
    void trustsOnlyExactlyTheSuppliedCertificate() throws Exception {
        SelfSignedCertificate certificate = certificate();
        X509TrustManager trustManager =
                trustManager(PinnedCertificate.trustManagerFor(certificate.certificate().toPath()));

        // No authorities at all: nothing from the system's trust store, and nothing trusted by issuance
        assertEquals(0, trustManager.getAcceptedIssuers().length);
        trustManager.checkServerTrusted(new X509Certificate[] {certificate.cert()}, "RSA");

        X509Certificate other = certificate().cert();
        assertThrows(CertificateException.class,
                () -> trustManager.checkServerTrusted(new X509Certificate[] {other}, "RSA"));
        // The pinned certificate further up the chain doesn't vouch for the one presented
        assertThrows(CertificateException.class,
                () -> trustManager.checkServerTrusted(new X509Certificate[] {other, certificate.cert()}, "RSA"));
        assertThrows(CertificateException.class,
                () -> trustManager.checkServerTrusted(new X509Certificate[0], "RSA"));
        assertThrows(CertificateException.class,
                () -> trustManager.checkClientTrusted(new X509Certificate[] {certificate.cert()}, "RSA"));
    }

    @Test
    void sameKeyInAnotherCertificateIsNotTrusted() throws Exception {
        // E.g. a renewal that kept the key: still a different certificate, so the file has to be replaced
        java.security.KeyPair keyPair = com.flower.crypt.PkiUtil.generateRsa2048KeyPair();
        javax.security.auth.x500.X500Principal subject = new javax.security.auth.x500.X500Principal("CN=dns");
        X509Certificate first = com.flower.crypt.PkiUtil.generateSelfSignedCertificate(keyPair, subject);
        X509Certificate second = com.flower.crypt.PkiUtil.generateSelfSignedCertificate(keyPair, subject);
        Path file = Files.writeString(dir.resolve("first.pem"), com.flower.crypt.PkiUtil.getCertificateAsPem(first));

        X509TrustManager trustManager = trustManager(PinnedCertificate.trustManagerFor(file));
        trustManager.checkServerTrusted(new X509Certificate[] {first}, "RSA");
        assertThrows(CertificateException.class,
                () -> trustManager.checkServerTrusted(new X509Certificate[] {second}, "RSA"));
    }

    @Test
    void validityIsCheckedAtEveryHandshake() throws Exception {
        SelfSignedCertificate certificate = certificate();
        AtomicReference<Date> now = new AtomicReference<>(new Date());
        X509TrustManager trustManager =
                trustManager(PinnedCertificate.trustManagerFor(certificate.certificate().toPath(), now::get));
        X509Certificate[] chain = {certificate.cert()};
        trustManager.checkServerTrusted(chain, "RSA");

        // The certificate expires while the server is running
        now.set(new Date(certificate.cert().getNotAfter().getTime() + 1000));
        assertThrows(CertificateExpiredException.class, () -> trustManager.checkServerTrusted(chain, "RSA"));

        now.set(new Date(certificate.cert().getNotBefore().getTime() - 1000));
        assertThrows(CertificateNotYetValidException.class, () -> trustManager.checkServerTrusted(chain, "RSA"));
    }

    @Test
    void rejectsCaCertificate() throws Exception {
        Path file = Path.of(getClass().getClassLoader().getResource("ca_true_cert.pem").toURI());
        String message = rejection(file);
        assertContains("is a CA certificate", message);
        assertContains("FlowerNet test CA", message);
    }

    @Test
    void rejectsMissingFile() {
        assertContains("not found", rejection(dir.resolve("nope.pem")));
    }

    @Test
    void rejectsDirectory() {
        assertContains("Not a file", rejection(dir));
    }

    @Test
    void rejectsUnreadableFile() throws Exception {
        Path file = Files.copy(certificate().certificate().toPath(), dir.resolve("locked.pem"));
        org.junit.jupiter.api.Assumptions.assumeTrue(file.toFile().setReadable(false, false) && !Files.isReadable(file),
                "can't make a file unreadable here (running as root?)");
        assertContains("Can't read", rejection(file));
    }

    @Test
    void rejectsFileThatIsNotPem() throws Exception {
        assertContains("Not a PEM certificate", rejection(Files.writeString(dir.resolve("text.pem"), "hello")));
        assertContains("Not a PEM certificate", rejection(Files.write(dir.resolve("empty.pem"), new byte[0])));
        // A valid certificate, but binary: the field asks for PEM
        assertContains("Not a PEM certificate",
                rejection(Files.write(dir.resolve("cert.der"), certificate().cert().getEncoded())));
    }

    @Test
    void rejectsMalformedCertificate() throws Exception {
        String pem = Files.readString(certificate().certificate().toPath());
        int middle = pem.length() / 2;
        String corrupted = pem.substring(0, middle) + "!!!!" + pem.substring(middle + 40);
        assertContains("Malformed", rejection(Files.writeString(dir.resolve("corrupted.pem"), corrupted)));
        assertContains("Malformed", rejection(Files.writeString(dir.resolve("header.pem"),
                "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n")));
    }

    @Test
    void rejectsPrivateKeyFile() throws Exception {
        assertContains("Not a PEM certificate", rejection(certificate().privateKey().toPath()));
    }

    @Test
    void rejectsSeveralCertificates() throws Exception {
        String both = Files.readString(certificate().certificate().toPath())
                + Files.readString(certificate().certificate().toPath());
        assertContains("exactly one", rejection(Files.writeString(dir.resolve("two.pem"), both)));
    }

    @Test
    void rejectsExpiredCertificate() throws Exception {
        Date now = new Date();
        SelfSignedCertificate expired = new SelfSignedCertificate("localhost",
                new Date(now.getTime() - TimeUnit.DAYS.toMillis(30)), new Date(now.getTime() - TimeUnit.DAYS.toMillis(1)));
        certificates.add(expired);
        assertContains("expired on", rejection(expired.certificate().toPath()));
    }

    @Test
    void rejectsCertificateNotValidYet() throws Exception {
        Date now = new Date();
        SelfSignedCertificate future = new SelfSignedCertificate("localhost",
                new Date(now.getTime() + TimeUnit.DAYS.toMillis(1)), new Date(now.getTime() + TimeUnit.DAYS.toMillis(30)));
        certificates.add(future);
        assertContains("isn't valid until", rejection(future.certificate().toPath()));
    }

    @Test
    void validityIsCheckedAtTheGivenTimeWhenLoading() throws Exception {
        SelfSignedCertificate certificate = certificate();
        Path file = certificate.certificate().toPath();
        Date afterExpiry = new Date(certificate.cert().getNotAfter().getTime() + 1000);
        assertContains("expired on", assertThrows(IllegalArgumentException.class,
                () -> PinnedCertificate.trustManagerFor(file, () -> afterExpiry)).getMessage());
    }
}
