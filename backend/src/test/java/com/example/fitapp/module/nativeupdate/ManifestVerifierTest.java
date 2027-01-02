package com.example.fitapp.module.nativeupdate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.example.fitapp.module.nativeupdate.UpdateFixture.*;
import static org.assertj.core.api.Assertions.*;

class ManifestVerifierTest {
    private static final String UPDATE_TEST = "com.fitapp.nativeapp.updateTest";
    private static final String REPAIR9 = "com.fitapp.nativeapp.repair9.updateTest";
    @TempDir Path root;

    @Test
    void sameVectorsAsAndroidAndSigner() throws Exception {
        var dir = Path.of("../scripts/native-release/vectors");
        var meta = StrictJson.object(Files.readAllBytes(dir.resolve("meta.json")));
        String keys = Files.readString(dir.resolve("keys.txt")).strip();
        var verifier = new ManifestVerifier(meta.required("applicationId").textValue(),
                meta.required("apiOrigin").textValue(), meta.required("trustEpoch").intValue(),
                meta.required("signerSha256").textValue(), keys);
        long now = meta.required("now").longValue();
        var valid = Files.readAllBytes(dir.resolve("valid.json"));
        var manifest = verifier.verify(valid, now);
        assertThat(manifest.sequence()).isPositive();
        assertThatThrownBy(() -> verifier.verify(valid, manifest.expiresAt())).isInstanceOf(IllegalArgumentException.class);
        try (var samples = Files.list(dir)) {
            var bad = samples.filter(p -> p.getFileName().toString().startsWith("invalid-")).toList();
            assertThat(bad.size()).isGreaterThanOrEqualTo(15);
            for (var path : bad) {
                byte[] invalid = Files.readAllBytes(path);
                assertThatThrownBy(() -> verifier.verify(invalid, now)).as(path.getFileName().toString())
                        .isInstanceOf(Exception.class);
            }
        }
    }

    private static UpdateChannel channel(UpdateFixture fixture, String applicationId, String origin) {
        var env = new MockEnvironment();
        fixture.settings.forEach(env::setProperty);
        env.setProperty("FIT_NATIVE_UPDATES_APPLICATION_ID", applicationId);
        env.setProperty("FIT_NATIVE_UPDATES_API_ORIGIN", origin);
        return new UpdateChannel(env);
    }

    @Test
    void repair9RequiresCanonicalLoopbackWithoutChangingExistingOrigins() throws Exception {
        var fixture = new UpdateFixture(root);
        fixture.ready(EPOCH);
        fixture.empty(false, EPOCH, GRANT);
        String loopback = "https://127.0.0.1:1024";
        String production = "https://fit.11-2.cn";
        assertThat(channel(fixture, REPAIR9, loopback).loginEpoch()).isEqualTo(EPOCH);
        assertThat(channel(fixture, REPAIR9, "https://127.0.0.1:65535").loginEpoch()).isEqualTo(EPOCH);
        for (String origin : new String[]{"https://updates.test.invalid", "https://10.0.2.2:19443"}) {
            assertThat(channel(fixture, UPDATE_TEST, origin).loginEpoch()).as(origin).isEqualTo(EPOCH);
            assertThat(channel(fixture, REPAIR9, origin).loginEpoch()).as(origin).isNull();
        }
        for (String origin : new String[]{production, "http://127.0.0.1:1024", "https://localhost:1024",
                "https://127.0.0.2:1024", "https://[::1]:1024", "https://user@127.0.0.1:1024",
                "https://127.0.0.1", "https://127.0.0.1:1023", "https://127.0.0.1:65536",
                "https://127.0.0.1:01024", loopback + "/", loopback + "?x", loopback + "#x"}) {
            assertThat(channel(fixture, REPAIR9, origin).loginEpoch()).as(origin).isNull();
        }
        assertThat(channel(fixture, "com.fitapp.nativeapp", production).loginEpoch()).isEqualTo(EPOCH);
        assertThat(channel(fixture, UPDATE_TEST, production).loginEpoch()).isNull();
        for (String id : new String[]{"com.fitapp.nativeapp", "com.fitapp.nativeapp.d48.updateTest",
                "com.fitapp.nativeapp.repair99.updateTest", REPAIR9 + ".debug"}) {
            assertThat(channel(fixture, id, loopback).loginEpoch()).as(id).isNull();
        }
    }

    @Test
    void validSignaturesCannotCrossApplicationOrPortOnLoopback() throws Exception {
        var fixture = new UpdateFixture(root);
        fixture.ready(EPOCH);
        String origin = fixture.settings.get("FIT_NATIVE_UPDATES_API_ORIGIN");
        var ordinary = channel(fixture, UPDATE_TEST, origin);
        var repair = channel(fixture, REPAIR9, origin);
        var otherPort = channel(fixture, REPAIR9, "https://127.0.0.1:65535");

        byte[] apk = {1, 2, 3};
        fixture.release(20, apk, EPOCH, GRANT);
        var first = ordinary.snapshot().current();
        try (var release = ordinary.open(first)) {
            assertThat(release.manifest().sequence()).isEqualTo(20);
        }
        assertThatThrownBy(() -> repair.open(first)).isInstanceOf(IllegalArgumentException.class);

        fixture.settings.put("FIT_NATIVE_UPDATES_APPLICATION_ID", REPAIR9);
        fixture.release(20, apk, EPOCH, GRANT);
        var second = repair.snapshot().current();
        try (var release = repair.open(second)) {
            assertThat(release.manifest().sequence()).isEqualTo(20);
        }
        assertThatThrownBy(() -> ordinary.open(second)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> otherPort.open(second)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void noImplicitEnablementAndNoCachedState() throws Exception {
        var fixture = new UpdateFixture(root);
        var env = new MockEnvironment();
        assertThat(new UpdateChannel(env).loginEpoch()).isNull();
        fixture.settings.forEach(env::setProperty);
        var channel = new UpdateChannel(env);
        fixture.empty(false, EPOCH, GRANT);
        assertThat(channel.loginEpoch()).isNull();
        fixture.ready(EPOCH);
        assertThat(channel.loginEpoch()).isEqualTo(EPOCH);
        fixture.empty(false, EPOCH, GRANT, GRANT);
        assertThat(channel.loginEpoch()).isNull();
        fixture.empty(false, EPOCH);
        assertThat(channel.loginEpoch()).isNull();
        fixture.empty(true, EPOCH, GRANT);
        assertThat(channel.loginEpoch()).isNull();
        fixture.empty(false, EPOCH, GRANT);
        for (String property : fixture.settings.keySet()) {
            var broken = new MockEnvironment();
            fixture.settings.forEach(broken::setProperty);
            broken.setProperty(property, "invalid");
            assertThat(new UpdateChannel(broken).loginEpoch()).as(property).isNull();
        }
        var main = fixture.settings.get("FIT_NATIVE_UPDATES_PUBLIC_KEYS").split(",")[0];
        for (var keys : new String[]{main, main + "," + main.replace("first", "second")}) {
            env.setProperty("FIT_NATIVE_UPDATES_PUBLIC_KEYS", keys);
            assertThat(new UpdateChannel(env).loginEpoch()).isNull();
        }
        var snapshot = root.resolve("state.json");
        Files.writeString(snapshot, Files.readString(snapshot).replace(GRANT, "1".repeat(32)));
        assertThat(channel.loginEpoch()).isNull();
        Files.writeString(snapshot, "{}");
        assertThat(channel.loginEpoch()).isNull();
    }

    @Test
    void failClosedOnWrongHashTruncatedFileOrMalformedManifest() throws Exception {
        var fixture = new UpdateFixture(root);
        var env = new MockEnvironment();
        fixture.settings.forEach(env::setProperty);
        var channel = new UpdateChannel(env);
        fixture.ready(EPOCH);
        fixture.release(Long.MAX_VALUE, new byte[]{1, 2, 3}, EPOCH, GRANT);
        var pointer = channel.snapshot().current();
        try (var release = channel.open(pointer)) {
            assertThat(release.manifest().sequence()).isEqualTo(Long.MAX_VALUE);
        }
        var dir = root.resolve("releases/" + Long.MAX_VALUE);
        var apk = dir.resolve("app.apk");
        Files.write(apk, new byte[]{4, 5, 6});
        assertThatThrownBy(() -> channel.open(pointer)).isInstanceOf(IllegalArgumentException.class);
        Files.write(apk, new byte[]{1, 2});
        assertThatThrownBy(() -> channel.open(pointer)).isInstanceOf(IllegalArgumentException.class);
        Files.delete(apk);
        assertThatThrownBy(() -> channel.open(pointer)).isInstanceOf(IllegalArgumentException.class);
        Files.write(apk, new byte[]{1, 2, 3});
        Files.writeString(dir.resolve("manifest.json"), "{}");
        assertThatThrownBy(() -> channel.open(pointer)).isInstanceOf(IllegalArgumentException.class);
    }
}
