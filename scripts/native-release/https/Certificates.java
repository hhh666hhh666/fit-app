import java.io.ByteArrayInputStream;
import java.security.AlgorithmParameters;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.CertPathValidator;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;

/** JDK 21. Accept only the public H1 root and leaf on stdin, never a keystore or candidate classes. */
final class Certificates {
    private static final String SKI = "2.5.29.14", AKI = "2.5.29.35", SAN = "2.5.29.17", EKU = "2.5.29.37";

    private static void check(boolean condition) throws CertificateException {
        if (!condition) throw new CertificateException();
    }

    private static X509Certificate read(String encoded, boolean root, Date when) throws Exception {
        byte[] der = Base64.getDecoder().decode(encoded);
        check(der.length > 0 && der.length <= 4096 && encoded.equals(Base64.getEncoder().encodeToString(der)));
        var input = new ByteArrayInputStream(der);
        var cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
        check(input.available() == 0 && Arrays.equals(cert.getEncoded(), der) && cert.getVersion() == 3
                && cert.getSerialNumber().signum() > 0);
        cert.checkValidity(when);
        long lifetime = cert.getNotAfter().getTime() - cert.getNotBefore().getTime();
        check(lifetime > 0 && lifetime <= 7 * 86400_000L);
        check(cert.getSigAlgOID().equals("1.2.840.10045.4.3.2") && cert.getPublicKey() instanceof ECPublicKey);
        var curve = AlgorithmParameters.getInstance("EC");
        curve.init(((ECPublicKey) cert.getPublicKey()).getParams());
        check(curve.getParameterSpec(ECGenParameterSpec.class).getName().equals("1.2.840.10045.3.1.7"));
        check(cert.getSubjectX500Principal().equals(new X500Principal(root ? "CN=fit-h1-root" : "CN=127.0.0.1")));
        check(Set.of("2.5.29.19", "2.5.29.15").equals(cert.getCriticalExtensionOIDs()));
        check(cert.getBasicConstraints() == (root ? 0 : -1));
        boolean[] usage = cert.getKeyUsage();
        int bit = root ? 5 : 0;  // keyCertSign or digitalSignature, exclusively
        check(usage != null && usage.length > bit);
        for (int i = 0; i < usage.length; i++) check(usage[i] == (i == bit));
        var extensions = cert.getNonCriticalExtensionOIDs();
        if (root) {
            check(Set.of(SKI).containsAll(extensions));
            check(cert.getIssuerX500Principal().equals(cert.getSubjectX500Principal()));
            cert.verify(cert.getPublicKey());
        } else {
            check(Set.of(SKI, AKI, SAN, EKU).containsAll(extensions) && extensions.containsAll(Set.of(SAN, EKU)));
            check(List.of("1.3.6.1.5.5.7.3.1").equals(cert.getExtendedKeyUsage()));
            var names = cert.getSubjectAlternativeNames();
            check(names != null && names.size() == 1 && List.of(7, "127.0.0.1").equals(names.iterator().next()));
            // An IPv4-mapped IPv6 address can also be rendered as 127.0.0.1.
            check(HexFormat.of().formatHex(cert.getExtensionValue(SAN)).equals("0408300687047f000001"));
        }
        return cert;
    }

    public static void main(String[] args) throws Exception {
        byte[] input = System.in.readNBytes(16385);
        String[] lines = new String(input, java.nio.charset.StandardCharsets.US_ASCII).split("\\R", -1);
        check(input.length <= 16384 && (lines.length == 2 || lines.length == 3 && lines[2].isEmpty()));
        boolean archive = args.length == 2 && "archive".equals(args[0]) && args[1].matches("[1-9][0-9]{0,11}");
        check(args.length == 0 || archive);
        var when = archive ? new Date(Math.multiplyExact(Long.parseLong(args[1]), 1000L)) : new Date();
        var ca = read(lines[0], true, when);
        var leaf = read(lines[1], false, when);
        check(!leaf.getPublicKey().equals(ca.getPublicKey()));
        check(leaf.getIssuerX500Principal().equals(ca.getSubjectX500Principal()));
        check(!leaf.getNotBefore().before(ca.getNotBefore()) && !leaf.getNotAfter().after(ca.getNotAfter()));
        leaf.verify(ca.getPublicKey());
        if (archive) {
            // Offline evidence only. The sealed H1 profile has no CRL or OCSP infrastructure.
            // This local path check cannot establish current authorization or a withdrawal decision.
            var path = CertificateFactory.getInstance("X.509").generateCertPath(List.of(leaf));
            var params = new PKIXParameters(Set.of(new TrustAnchor(ca, null)));
            params.setDate(when);
            params.setRevocationEnabled(false);
            CertPathValidator.getInstance("PKIX").validate(path, params);
        } else {
            verifyLive(ca, leaf);
        }
        System.out.println("OK");
    }

    private static void verifyLive(X509Certificate ca, X509Certificate leaf) throws Exception {
        var anchors = KeyStore.getInstance("PKCS12");
        anchors.load(null, null);
        anchors.setCertificateEntry("root", ca);
        var factory = TrustManagerFactory.getInstance("PKIX");
        factory.init(anchors);
        var managers = factory.getTrustManagers();
        check(managers.length == 1 && managers[0] instanceof X509TrustManager);
        ((X509TrustManager) managers[0]).checkServerTrusted(new X509Certificate[] { leaf }, "ECDHE_ECDSA");
    }
}
