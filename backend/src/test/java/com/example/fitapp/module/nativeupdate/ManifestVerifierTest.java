package com.example.fitapp.module.nativeupdate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.example.fitapp.module.nativeupdate.UpdateFixture.*;
import static org.assertj.core.api.Assertions.*;

class ManifestVerifierTest {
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
