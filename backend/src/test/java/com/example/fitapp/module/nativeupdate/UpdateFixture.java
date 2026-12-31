package com.example.fitapp.module.nativeupdate;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.*;

/** 仅在本次测试进程内生成隔离签名对，测试工作目录只存合成成品和状态。 */
public final class UpdateFixture {
    public static final String EPOCH = "a1".repeat(16);
    public static final String GRANT = "b2".repeat(16);
    static final ObjectMapper JSON = new ObjectMapper();
    final Path root;
    private final KeyPair primary;
    final Map<String, String> settings = new HashMap<>();
    private long generation;

    public UpdateFixture(Path root) throws Exception {
        this.root = root;
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        primary = generator.generateKeyPair();
        settings.put("FIT_NATIVE_UPDATES_ENABLED", "true");
        settings.put("FIT_NATIVE_UPDATES_DIR", root.toAbsolutePath().toString());
        settings.put("FIT_NATIVE_UPDATES_APPLICATION_ID", "com.fitapp.nativeapp.updateTest");
        settings.put("FIT_NATIVE_UPDATES_API_ORIGIN", "https://127.0.0.1:19443");
        settings.put("FIT_NATIVE_UPDATES_TRUST_EPOCH", "1");
        settings.put("FIT_NATIVE_UPDATES_SIGNER_SHA256", "a".repeat(64));
        settings.put("FIT_NATIVE_UPDATES_PUBLIC_KEYS", "first:" + spki(primary) + ",second:" + spki(generator.generateKeyPair()));
        settings.put("spring.flyway.enabled", "false");
    }

    public Map<String, String> settings() { return Map.copyOf(settings); }

    private static String spki(KeyPair pair) {
        return Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
    }

    private static String digest(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    public void ready(String epoch) throws Exception {
        Files.writeString(root.resolve("migration.ready"), epoch + "\n");
    }

    public void empty(boolean paused, String epoch, String... audience) throws Exception {
        state(paused, epoch, audience, null);
    }

    private void state(boolean paused, String epoch, String[] audience, Map<String, Object> pointer) throws Exception {
        var state = new LinkedHashMap<String,Object>();
        state.put("schema", 1);
        state.put("generation", ++generation);
        state.put("authEpoch", epoch);
        state.put("audience", audience);
        state.put("paused", paused);
        state.put("current", pointer);
        state.put("snapshotSha256", "a".repeat(64));
        state.put("pending", null);
        state.put("checksum", digest(JSON.writeValueAsBytes(state)));
        var temp = Files.write(root.resolve("next"), JSON.writeValueAsBytes(state));
        Files.move(temp, root.resolve("state.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    public void release(long sequence, byte[] apk, String epoch, String... audience) throws Exception {
        var body = JSON.createObjectNode().put("schema",1).put("keyId","first")
                .put("applicationId",settings.get("FIT_NATIVE_UPDATES_APPLICATION_ID"))
                .put("apiOrigin",settings.get("FIT_NATIVE_UPDATES_API_ORIGIN"))
                .put("channel","stable").put("trustEpoch",1).put("sequence",sequence)
                .put("versionCode",2).put("versionName","1.0.0").put("minSdk",26)
                .put("apkBytes",apk.length).put("apkSha256",digest(apk))
                .put("signerSha256",settings.get("FIT_NATIVE_UPDATES_SIGNER_SHA256"))
                .put("sourceCommit","a".repeat(40)).put("issuedAt",Instant.now().getEpochSecond())
                .put("expiresAt",Instant.now().getEpochSecond()+300).put("notes","隔离演练");
        byte[] raw = JSON.writeValueAsBytes(body);
        var signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(primary.getPrivate());
        signer.update("fit-native-update-v1\0".getBytes(StandardCharsets.US_ASCII));
        signer.update(raw);
        var b64 = Base64.getUrlEncoder().withoutPadding();
        var manifest = JSON.writeValueAsBytes(Map.of("keyId","first","payload",b64.encodeToString(raw),
                "signature",b64.encodeToString(signer.sign())));
        var dir = Files.createDirectories(root.resolve("releases").resolve(Long.toString(sequence)));
        Files.write(dir.resolve("app.apk"), apk);
        Files.write(dir.resolve("manifest.json"), manifest);
        state(false, epoch, audience,
                Map.of("sequence",sequence,"manifestSha256",digest(manifest),"apkSha256",digest(apk)));
    }
}
