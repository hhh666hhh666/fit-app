package com.example.fitapp.module.nativeupdate;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

import static com.example.fitapp.module.nativeupdate.StrictJson.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.READ;

/** 唯一写者是外部校验器。每次从只读父目录打开当前文件，不缓存资格或指针。 */
@Component
public final class UpdateChannel {
    private final Path root;
    private final ManifestVerifier verifier;

    public UpdateChannel(Environment env) {
        Path directory = null;
        ManifestVerifier pins = null;
        try {
            if ("true".equals(env.getProperty("FIT_NATIVE_UPDATES_ENABLED"))
                    && "false".equals(env.getProperty("spring.flyway.enabled"))
                    && "false".equals(env.getProperty("fitapp.logs.migrate", "false"))) {
                directory = Path.of(env.getRequiredProperty("FIT_NATIVE_UPDATES_DIR"));
                require(directory.isAbsolute() && directory.normalize().equals(directory));
                pins = new ManifestVerifier(env.getRequiredProperty("FIT_NATIVE_UPDATES_APPLICATION_ID"),
                        env.getRequiredProperty("FIT_NATIVE_UPDATES_API_ORIGIN"),
                        Integer.parseInt(env.getRequiredProperty("FIT_NATIVE_UPDATES_TRUST_EPOCH")),
                        env.getRequiredProperty("FIT_NATIVE_UPDATES_SIGNER_SHA256"),
                        env.getRequiredProperty("FIT_NATIVE_UPDATES_PUBLIC_KEYS"));
            }
        } catch (RuntimeException | GeneralSecurityException invalid) {
            // 分发配置缺失或损坏，保持业务服务可用。
        }
        root = directory;
        verifier = pins;
    }

    public String loginEpoch() {
        try {
            return snapshot().epoch();
        } catch (IOException | RuntimeException unavailable) {
            return null;
        }
    }

    record Snapshot(long generation, String epoch, Set<String> audience, Pointer current) {}
    record Pointer(long sequence, String manifestSha256, String apkSha256) {}

    Snapshot snapshot() throws IOException {
        require(verifier != null);
        directory(root);
        byte[] raw = read(root.resolve("state.json"), 8 * 1024 * 1024);
        JsonNode state = object(raw);
        checkSnapshot(raw, sha256(state, "checksum"));
        require(state.size() == 9 && positive(state, "schema") == 1);
        sha256(state, "snapshotSha256");
        JsonNode pending = state.required("pending");
        require(pending.isNull() || pending.isBoolean() && pending.booleanValue());
        require(state.required("paused").isBoolean() && !state.get("paused").booleanValue());
        String epoch = text(state, "authEpoch");
        require(epoch.matches("[a-f0-9]{32}"));
        String marker = new String(read(root.resolve("migration.ready"), 64), StandardCharsets.US_ASCII);
        require(marker.equals(epoch) || marker.equals(epoch + "\n") || marker.equals(epoch + "\r\n"));
        Set<String> audience = new HashSet<>();
        require(state.required("audience").isArray());
        for (var id : state.get("audience")) {
            require(id.isTextual() && id.textValue().matches("[a-f0-9]{32}") && audience.add(id.textValue()));
        }
        require(!audience.isEmpty());
        JsonNode current = state.required("current");
        Pointer pointer = null;
        if (!current.isNull()) {
            require(current.isObject() && current.size() == 3);
            pointer = new Pointer(positive(current, "sequence"), sha256(current, "manifestSha256"),
                    sha256(current, "apkSha256"));
        }
        long generation = positive(state, "generation");
        require(generation <= 9_007_199_254_740_991L);
        return new Snapshot(generation, epoch, Set.copyOf(audience), pointer);
    }

    /** 与外部校验器的提交格式相同，去掉末尾校验字段，保留右花括号。只用于检测意外损坏。 */
    private static void checkSnapshot(byte[] raw, String checksum) throws IOException {
        byte[] suffix = (",\"checksum\":\"" + checksum + "\"}").getBytes(StandardCharsets.US_ASCII);
        int end = raw.length - suffix.length;
        require(end > 0 && Arrays.equals(raw, end, raw.length, suffix, 0, suffix.length));
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(raw, 0, end);
            digest.update((byte) '}');
            require(HexFormat.of().formatHex(digest.digest()).equals(checksum));
        } catch (GeneralSecurityException unavailable) {
            throw new IOException();
        }
    }

    record Release(ManifestVerifier.Verified manifest, FileChannel apk) implements AutoCloseable {
        @Override
        public void close() throws IOException { apk.close(); }
    }

    /** 校验后沿用同一个打开的文件，切换目录不能把旧清单和新包拼在一起。 */
    Release open(Pointer pointer) throws IOException, GeneralSecurityException {
        Path releases = directory(root.resolve("releases"));
        Path version = directory(releases.resolve(Long.toString(pointer.sequence())));
        byte[] raw = read(version.resolve("manifest.json"), ManifestVerifier.LIMIT);
        var digest = MessageDigest.getInstance("SHA-256");
        require(HexFormat.of().formatHex(digest.digest(raw)).equals(pointer.manifestSha256()));
        var manifest = verifier.verify(raw, Instant.now().getEpochSecond());
        require(manifest.sequence() == pointer.sequence() && manifest.apkSha256().equals(pointer.apkSha256()));
        Path path = version.resolve("app.apk");
        require(Files.isRegularFile(path, NOFOLLOW_LINKS));
        FileChannel apk = FileChannel.open(path, READ, NOFOLLOW_LINKS);
        try {
            require(apk.size() == manifest.apkBytes());
            var buffer = java.nio.ByteBuffer.allocate(64 * 1024);
            while (apk.position() < manifest.apkBytes()) {
                if (apk.read(buffer) <= 0) throw new IOException();
                digest.update(buffer.flip());
                buffer.clear();
            }
            require(apk.position() == manifest.apkBytes() && apk.size() == manifest.apkBytes()
                    && HexFormat.of().formatHex(digest.digest()).equals(pointer.apkSha256()));
            return new Release(manifest, apk.position(0));
        } catch (IOException | RuntimeException failure) {
            apk.close();
            throw failure;
        }
    }

    private static Path directory(Path path) {
        require(Files.isDirectory(path, NOFOLLOW_LINKS));
        return path;
    }

    private static byte[] read(Path path, int limit) throws IOException {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS));
        try (InputStream input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            require(bytes.length <= limit);
            return bytes;
        }
    }
}
