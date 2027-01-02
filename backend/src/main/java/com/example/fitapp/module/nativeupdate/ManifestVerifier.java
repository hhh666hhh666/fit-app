package com.example.fitapp.module.nativeupdate;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import java.util.regex.Pattern;

import static com.example.fitapp.module.nativeupdate.StrictJson.*;

/** 只信任独立部署的公钥、证书指纹、来源和代次。签名覆盖原始载荷。 */
final class ManifestVerifier {
    private static final byte[] DOMAIN = "fit-native-update-v1\0".getBytes(StandardCharsets.US_ASCII);
    private static final String PART = "(?:0|[1-9][0-9]*)";
    private static final Pattern UNSAFE_NOTES = Pattern.compile(
            "(?i)[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\x7f-\\x9f<>]|[a-z][a-z0-9+.-]*://"
                    + "|\\b(?:mailto|javascript|data|intent|tel):|\\[[^\\]]*\\]\\(");
    static final int LIMIT = 32 * 1024;
    private final Map<String, PublicKey> keys = new HashMap<>();
    private final String applicationId;
    private final String origin;
    private final int trustEpoch;
    private final String signer;

    ManifestVerifier(String applicationId, String origin, int trustEpoch, String signer, String publicKeys)
            throws GeneralSecurityException {
        this.applicationId = applicationId;
        this.origin = origin;
        this.trustEpoch = trustEpoch;
        this.signer = signer;
        var uri = URI.create(origin);
        require(uri.getHost() != null && uri.getHost().equals(uri.getHost().toLowerCase(Locale.ROOT)));
        int port = uri.getPort();
        require(port == -1 || port > 0 && port <= 65535 && port != 443);
        require(origin.equals("https://" + uri.getHost() + (port < 0 ? "" : ":" + port)));
        boolean loopback = port >= 1024 && uri.getHost().equals("127.0.0.1");
        boolean isolated = loopback || origin.equals("https://updates.test.invalid")
                || port >= 1024 && uri.getHost().equals("10.0.2.2");
        require("com.fitapp.nativeapp".equals(applicationId) && origin.equals("https://fit.11-2.cn")
                || "com.fitapp.nativeapp.updateTest".equals(applicationId) && isolated
                || "com.fitapp.nativeapp.repair9.updateTest".equals(applicationId) && loopback);
        require(trustEpoch > 0 && signer.matches("[0-9a-f]{64}"));

        var params = AlgorithmParameters.getInstance("EC");
        params.init(new ECGenParameterSpec("secp256r1"));
        var p256 = params.getParameterSpec(ECParameterSpec.class);
        for (String entry : publicKeys.split(",", -1)) {
            String[] pair = entry.split(":", -1);
            require(pair.length == 2 && pair[0].matches("[A-Za-z0-9_-]{1,32}"));
            byte[] spki = Base64.getDecoder().decode(pair[1]);
            var key = (ECPublicKey) KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(spki));
            require(Base64.getEncoder().encodeToString(key.getEncoded()).equals(pair[1]));
            var ec = key.getParams();
            require(p256.getCurve().equals(ec.getCurve()) && p256.getGenerator().equals(ec.getGenerator())
                    && p256.getOrder().equals(ec.getOrder()) && p256.getCofactor() == ec.getCofactor());
            require(!keys.containsValue(key) && keys.putIfAbsent(pair[0], key) == null);
        }
        require(keys.size() >= 2);
    }

    record Envelope(String keyId, String payload, String signature) {}
    record Verified(Envelope envelope, long sequence, long apkBytes, String apkSha256, long issuedAt, long expiresAt) {
        void checkTime(long now) {
            require(issuedAt <= now + 300 && expiresAt > now && expiresAt > issuedAt
                    && expiresAt - issuedAt <= 180L * 86_400);
        }
    }

    Verified verify(byte[] raw, long now) throws IOException, GeneralSecurityException {
        require(raw.length <= LIMIT);
        var outer = object(raw);
        require(outer.size() == 3);
        var envelope = new Envelope(text(outer, "keyId"), text(outer, "payload"), text(outer, "signature"));
        require(keys.containsKey(envelope.keyId()));
        byte[] payload = decode(envelope.payload());
        var signature = Signature.getInstance("SHA256withECDSA");
        signature.initVerify(keys.get(envelope.keyId()));
        signature.update(DOMAIN);
        signature.update(payload);
        require(signature.verify(decode(envelope.signature())));

        var body = object(payload);
        require(body.size() == 17 && positive(body, "schema") == 1
                && text(body, "keyId").equals(envelope.keyId())
                && text(body, "applicationId").equals(applicationId)
                && text(body, "channel").equals("stable") && text(body, "apiOrigin").equals(origin)
                && positive(body, "trustEpoch") == trustEpoch && positive(body, "versionCode") <= 2_100_000_000L
                && text(body, "versionName").matches(PART + "[.]" + PART + "[.]" + PART)
                && positive(body, "minSdk") == 26 && positive(body, "apkBytes") <= 268_435_456L
                && sha256(body, "signerSha256").equals(signer) && text(body, "sourceCommit").matches("[0-9a-f]{40}"));
        String notes = text(body, "notes");
        require(!notes.isBlank() && notes.codePointCount(0, notes.length()) <= 2000
                && StandardCharsets.UTF_8.newEncoder().canEncode(notes) && !UNSAFE_NOTES.matcher(notes).find());
        var result = new Verified(envelope, positive(body, "sequence"), positive(body, "apkBytes"),
                sha256(body, "apkSha256"), positive(body, "issuedAt"), positive(body, "expiresAt"));
        result.checkTime(now);
        return result;
    }

    private static byte[] decode(String value) {
        byte[] bytes = Base64.getUrlDecoder().decode(value);
        require(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(value));
        return bytes;
    }
}
