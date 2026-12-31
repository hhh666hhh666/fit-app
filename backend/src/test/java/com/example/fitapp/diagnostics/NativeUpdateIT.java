package com.example.fitapp.diagnostics;

import com.example.fitapp.module.account.dto.DeleteAccountDTO;
import com.example.fitapp.module.account.dto.PasswordDTO;
import com.example.fitapp.module.account.service.AccountService;
import com.example.fitapp.module.auth.dto.LoginDTO;
import com.example.fitapp.module.auth.dto.RegisterDTO;
import com.example.fitapp.module.auth.service.AuthService;
import com.example.fitapp.module.auth.vo.LoginVO;
import com.example.fitapp.module.nativeupdate.UpdateFixture;
import com.example.fitapp.security.JwtUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static com.example.fitapp.module.nativeupdate.UpdateFixture.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 真实 MySQL。管理员只初始化隔离实例，三种身份通过各自连接运行迁移、准入和业务。 */
@SpringBootTest(properties = {
        "FITAPP_JWT_SECRET=isolated-test-fixture-key-for-native-update-integration-only",
        "logging.level.com.example.fitapp=info", "fitapp.storage.migrate-on-start=false"})
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class NativeUpdateIT {
    private static final String STABLE = "/api/native-updates/stable";
    private static final String APK = STABLE + "/1/apk";
    private static final String OTHER = "cd".repeat(16);
    private static final byte[] FILE = {0x50, 0x4b, 1, 2};
    private static final Path SQL = Path.of("../scripts/native-release/db");
    private static MySQLContainer<?> mysql;
    private static UpdateFixture files;
    private static String url;
    private static JdbcTemplate admin;
    private static DriverManagerDataSource migration;
    private static JdbcTemplate admission;
    private static LogStatus logs;
    @TempDir static Path root;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        files = new UpdateFixture(root);
        files.settings().forEach((name, value) -> registry.add(name, () -> value));
        registry.add("fitapp.storage.photo-dir", () -> root.resolve("photos").toString());
        if ("true".equals(System.getenv("FIT_TEST_DISPOSABLE_NATIVE_DB"))) {
            int port = Integer.parseInt(System.getenv("FIT_MYSQL_PORT"));
            url = "jdbc:mysql://127.0.0.1:" + port + "/fit_app?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
            admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", System.getenv("FIT_TEST_ROOT_PASSWORD")));
            var actual = Path.of(admin.queryForObject("SELECT @@datadir", String.class)).toRealPath();
            assertThat(actual).isEqualTo(Path.of(System.getenv("FIT_TEST_DATADIR")).toRealPath());
            assertThat(actual.getParent().getParent()).isEqualTo(SQL.resolve("target").toRealPath());
            assertThat(admin.queryForObject("SELECT @@bind_address", String.class)).isEqualTo("127.0.0.1");
            admin.execute("CREATE USER 'fit_service'@'%' IDENTIFIED BY 'test'");
        } else {
            mysql = new MySQLContainer<>("mysql:8").withDatabaseName("fit_app")
                    .withUsername("fit_service").withPassword("test");
            mysql.start();
            url = mysql.getJdbcUrl() + (mysql.getJdbcUrl().contains("?") ? "&" : "?") + "serverTimezone=Asia/Shanghai";
            admin = new JdbcTemplate(new DriverManagerDataSource(url, "root", mysql.getPassword()));
        }
        new ResourceDatabasePopulator(new ClassPathResource("fit-service.sql")).execute(admin.getDataSource());
        migration = new DriverManagerDataSource(url, "fit_migration", "test");
        admission = new JdbcTemplate(new DriverManagerDataSource(url, "fit_admission", "test"));
        logs = new LogStatus(root);
        // 原启动流程只扫描业务迁移。独立进程接手已有库时仍核对日志巡检与暂停。
        var legacy = new DriverManagerDataSource(url, "fit_service", "test");
        Flyway.configure().dataSource(legacy).locations("classpath:db/migration").load().migrate();
        assertThatThrownBy(() -> ControlledMigration.migrate("business", migration, logs))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ControlledMigration.migrate("native-update", legacy, logs))
                .isInstanceOf(IllegalStateException.class);
        long now = Instant.now().getEpochSecond();
        Files.writeString(root.resolve("file"), "file " + (now - now%3600) + " " + now + " " + now + " OK 0");
        Files.writeString(root.resolve("db"), "db " + (now - (now-300)%3600) + " " + now + " 0 DISABLED 0");
        ControlledMigration.migrate("business", migration, logs);
        assertThat(admin.queryForList("SHOW TABLES LIKE '%native_update%'")).isEmpty();
        admin.execute("REVOKE ALL PRIVILEGES, GRANT OPTION FROM 'fit_service'@'%'");
        grants("runtime.sql");
        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> "fit_service");
        registry.add("spring.datasource.password", () -> "test");
    }

    private static void grants(String file) {
        new ResourceDatabasePopulator(new FileSystemResource(SQL.resolve(file))).execute(admin.getDataSource());
    }

    @AfterAll
    static void stop() {
        if (mysql != null) mysql.stop();
    }

    @Autowired private MockMvc mvc;
    @Autowired private AuthService auth;
    @Autowired private JwtUtil jwt;
    @Autowired private AccountService accounts;
    @Autowired private TransactionTemplate tx;
    @Autowired private JdbcTemplate runtime;
    @Autowired private ObjectMapper json;

    @Test
    void upgradeRecoveryAndDeletionThroughRestrictedRuntime() throws Exception {
        var legacy = register("legacy");
        assertThat(jwt.parseToken(login("legacy")).updateEpoch()).isNull();
        request(STABLE, legacy.token()).andExpect(status().isServiceUnavailable());
        runtime.update("UPDATE user SET admin=1 WHERE id=?", legacy.userId());
        verifySpaceCleanup(legacy.token());
        accounts.delete(legacy.userId(), deletion("legacy"));
        ControlledMigration.migrate("native-update", migration, logs);
        ControlledMigration.migrate("native-update", migration, logs);
        grants("after.sql");
        assertThat(runtime.queryForObject("SELECT count(*) FROM native_update_grant", Integer.class)).isZero();
        for (var sql : new String[]{"DELETE FROM native_update_grant", "UPDATE native_update_grant SET grant_id=grant_id",
                "INSERT INTO native_update_grant VALUES(9,random_bytes(16),random_bytes(16))",
                "ALTER TABLE native_update_grant ADD x INT", "DROP TABLE native_update_grant",
                "CREATE TEMPORARY TABLE native_update_grant (id INT)", "SELECT * FROM flyway_native_update_history"}) {
            assertThatThrownBy(() -> runtime.execute(sql)).as(sql).isInstanceOf(DataAccessException.class);
        }
        var actor = register("invited");
        var other = register("second");
        runtime.update("UPDATE user SET admin=1,token_version=3 WHERE id=?", actor.userId());
        files.ready(EPOCH);
        files.empty(false, EPOCH, GRANT, OTHER);
        String token = login("invited");
        assertThat(jwt.parseToken(token).updateEpoch()).isEqualTo(EPOCH);
        for (var path : new String[]{STABLE, APK}) {
            for (var invalid : new String[]{"", "agent-invalid", actor.token(), other.token()}) {
                request(path, invalid).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(401));
            }
            request(path, token).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value(403));
        }
        invite(actor.userId(), GRANT, EPOCH);
        invite(other.userId(), OTHER, EPOCH);
        verifySpaceCleanup(token);
        assertThat(ids()).containsExactly(actor.userId(), other.userId());
        request(STABLE, token).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").doesNotHaveJsonPath());
        request(APK, token).andExpect(status().isNotFound());
        files.release(1, FILE, EPOCH, GRANT, OTHER);
        delivered(token);
        for (var bad : new String[]{"0","01","-1","9223372036854775808","invalid"}) {
            request(STABLE + "/" + bad + "/apk", token).andExpect(status().isBadRequest());
        }
        mvc.perform(get(APK).header("Authorization","Bearer " + token).header("Range","bytes=0-1"))
                .andExpect(status().isRequestedRangeNotSatisfiable()).andExpect(jsonPath("$.code").value(416));
        files.empty(true, EPOCH, GRANT, OTHER);
        assertThat(jwt.parseToken(login("invited")).updateEpoch()).isNull();
        for (var path : new String[]{STABLE, APK}) request(path, token).andExpect(status().isServiceUnavailable());
        files.release(1, FILE, EPOCH, OTHER);
        request(APK, token).andExpect(status().isForbidden());

        var password = new PasswordDTO();
        password.setOldPassword("fixture-original");
        password.setNewPassword("fixture-updated");
        var refreshed = accounts.changePassword(actor.userId(), password);
        assertThat(jwt.parseToken(refreshed.token()).updateEpoch()).isNull();
        request(STABLE, token).andExpect(jsonPath("$.code").value(401));
        // 模拟只读回版本 3 的快照并核实存续者。业务可读，更新必须新代次、新邀请、重新验密。
        files.empty(true, EPOCH, OTHER);
        runtime.update("UPDATE user SET token_version=3 WHERE id=?", actor.userId());
        admission.update("DELETE FROM native_update_grant");
        String epoch = "ef".repeat(16);
        String renewed = "fa".repeat(16), second = "fc".repeat(16);
        invite(actor.userId(), renewed, epoch);
        invite(other.userId(), second, epoch);
        files.release(1, FILE, epoch, renewed, second);
        request(STABLE, token).andExpect(status().isServiceUnavailable());
        files.ready(epoch);
        for (var path : new String[]{STABLE, APK}) request(path, token).andExpect(jsonPath("$.code").value(401));
        mvc.perform(get("/api/account").header("Authorization","Bearer " + token)).andExpect(jsonPath("$.code").value(0));
        String reauthenticated = login("invited", "fixture-updated");
        delivered(reauthenticated);
        var deletion = deletion("invited");
        deletion.setPassword("fixture-updated");
        tx.executeWithoutResult(status -> {
            accounts.delete(actor.userId(), deletion);
            assertThat(ids()).containsExactly(other.userId());
            status.setRollbackOnly();
        });
        assertThat(ids()).containsExactly(actor.userId(), other.userId());
        delivered(reauthenticated);
        accounts.delete(actor.userId(), deletion);
        assertThat(ids()).containsExactly(other.userId());
        request(APK, reauthenticated).andExpect(jsonPath("$.code").value(401));
        register("invited");
        request(APK, login("invited")).andExpect(status().isForbidden());
        delivered(login("second"));
    }

    /** 建邀请表前后均通过受限运行连接，走管理员鉴权、预览、确认及实际事务。 */
    private void verifySpaceCleanup(String token) throws Exception {
        assertThat(runtime.queryForObject("SELECT CURRENT_USER()", String.class)).isEqualTo("fit_service@%");
        assertThat(runtime.queryForList("SELECT * FROM information_schema.schema_privileges")).isEmpty();
        runtime.update("""
                INSERT INTO log_error_group(fingerprint,first_ms,last_ms)
                VALUES ('empty',1,1),('active',1,1),('late',1,1)
                """);
        String insert = """
                INSERT INTO log_error_event(event_key,fingerprint,started_ms,terminal_ms,written_ms,expires_ms,
                    source,route_key,site_key,error_type,reason_code)
                VALUES (?,?,1,1,1,1,'SERVER','private','','IO','UNKNOWN')
                """;
        runtime.update(insert, "first", "active");
        String ticket = preview(token, "EMPTY_GROUPS", 2);
        // 预览后新增明细，确认时必须跳过这个分组。
        runtime.update(insert, "next", "late");
        cleanOnce(token, ticket, 1, 1);
        assertThat(runtime.queryForList("SELECT fingerprint FROM log_error_group ORDER BY fingerprint", String.class))
                .containsExactly("active", "late");
        cleanOnce(token, preview(token, "ERRORS", 2), 2, 0);
        assertThat(runtime.queryForList("SELECT event_key FROM log_error_event")).isEmpty();
        cleanOnce(token, preview(token, "EMPTY_GROUPS", 2), 2, 0);
        assertThat(runtime.queryForList("SELECT fingerprint FROM log_error_group")).isEmpty();
    }

    private String preview(String token, String category, int count) throws Exception {
        var response = mvc.perform(post("/api/admin/space/preview").header("Authorization", "Bearer " + token)
                        .contentType("application/json").content("""
                                {"category":"%s","before":"2020-01-01"}
                                """.formatted(category)))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.count").value(count))
                .andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray()).at("/data/ticket").asText();
    }

    private void cleanOnce(String token, String ticket, int removed, int skipped) throws Exception {
        var request = post("/api/admin/space/clean").header("Authorization", "Bearer " + token)
                .contentType("application/json").content("""
                        {"ticket":"%s","confirmation":"永久删除"}
                        """.formatted(ticket));
        mvc.perform(request).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.removed").value(removed)).andExpect(jsonPath("$.data.skipped").value(skipped));
        mvc.perform(request).andExpect(jsonPath("$.code").value(409));
    }

    private void invite(long user, String grant, String epoch) {
        admission.update("INSERT INTO native_update_grant VALUES (?,UNHEX(?),UNHEX(?))", user, grant, epoch);
    }

    private java.util.List<Long> ids() {
        return runtime.queryForList("SELECT user_id FROM native_update_grant ORDER BY user_id", Long.class);
    }

    private LoginVO register(String user) {
        var dto = new RegisterDTO();
        dto.setUsername(user);
        dto.setPassword("fixture-original");
        return auth.register(dto);
    }

    private String login(String user) { return login(user, "fixture-original"); }

    private String login(String user, String password) {
        var dto = new LoginDTO();
        dto.setUsername(user);
        dto.setPassword(password);
        return auth.login(dto).token();
    }

    private static DeleteAccountDTO deletion(String user) {
        var dto = new DeleteAccountDTO();
        dto.setUsername(user);
        dto.setPassword("fixture-original");
        return dto;
    }

    private ResultActions request(String path, String token) throws Exception {
        return mvc.perform(get(path).header("Authorization", "Bearer " + token))
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(header().string("X-Content-Type-Options","nosniff"));
    }

    private void delivered(String token) throws Exception {
        request(STABLE, token).andExpect(status().isOk()).andExpect(jsonPath("$.data.keyId").value("first"));
        request(APK, token).andExpect(status().isOk()).andExpect(content().bytes(FILE))
                .andExpect(header().string("Content-Length","4"))
                .andExpect(content().contentType("application/vnd.android.package-archive"));
    }
}
