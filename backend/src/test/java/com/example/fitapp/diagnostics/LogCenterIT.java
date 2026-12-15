package com.example.fitapp.diagnostics;

import com.example.fitapp.security.JwtUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import java.nio.file.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Testcontainers
@SpringBootTest(properties = {"fitapp.logs.query=true","fitapp.logs.change=true","fitapp.logs.origin=https://admin.test",
        "FITAPP_JWT_SECRET=isolated-test-fixture-key-for-log-center-integration-only"})
@AutoConfigureMockMvc
class LogCenterIT {
    @Container
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8").withDatabaseName("fit_app")
            .withUsername("fit_service")
            .withCopyFileToContainer(MountableFile.forClasspathResource("fit-service.sql"),
                    "/docker-entrypoint-initdb.d/fit-service.sql")
            .withCommand("--log-bin=mysql-bin", "--server-id=1", "--binlog-format=ROW",
                    "--binlog-expire-logs-seconds=2592000");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> mysql.getJdbcUrl() + (mysql.getJdbcUrl().contains("?") ? "&" : "?") + "serverTimezone=Asia/Shanghai");
        registry.add("spring.datasource.username", mysql::getUsername);
        registry.add("spring.datasource.password", mysql::getPassword);
    }

    @Autowired JdbcTemplate db;
    @Autowired ErrorIndex index;
    @Autowired MockMvc mvc;
    @Autowired JwtUtil jwt;
    @TempDir Path root;

    @Test
    void freshAuthorizationForEveryReadAndUpdate() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin) VALUES(71,'fixture','x',1)");
        String token = "Bearer " + jwt.generateToken(71L, 0);
        String prefix = "/api/admin/logs/";
        for (String path : new String[]{"requests","errors","state"}) {
            for (String credential : new String[]{"", "Bearer agent-invalid"}) {
                mvc.perform(post(prefix + path).header("Authorization",credential)
                        .cookie(new jakarta.servlet.http.Cookie("token", "ignored"))
                        .contentType("application/json").content("{}"))
                        .andExpect(jsonPath("$.code").value(401)).andExpect(header().string("Cache-Control","no-store"));
            }
        }
        mvc.perform(get(prefix + "status").header("Authorization",token)).andExpect(jsonPath("$.code").value(0));
        mvc.perform(post(prefix + "state").header("Authorization",token).header("Host","admin.test")
                .contentType("application/json").content("{}")).andExpect(jsonPath("$.code").value(400));
        db.update("UPDATE user SET admin=0 WHERE id=71");
        for (String path : new String[]{"requests","errors","state"})
            mvc.perform(post(prefix + path).header("Authorization",token).contentType("application/json")
                    .content("{}")).andExpect(jsonPath("$.code").value(403));
        mvc.perform(get(prefix + "status").header("Authorization",token)).andExpect(jsonPath("$.code").value(403));
    }

    private LogEvent event(String route, String version, long time) {
        return new LogEvent(Trace.random(),route,"IO","UNKNOWN",time,time,version,"dev",
                500,500,555,"JwtInterceptor:42",Trace.random(),Trace.random(),null);
    }

    @Test
    void legacyProofOnlyAllowsZeroOnIsolatedServerWithoutBinlog() throws Exception {
        try (var isolated = new MySQLContainer<>("mysql:8").withCommand("--skip-log-bin")) {
            isolated.start();
            var source = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                    isolated.getJdbcUrl(), isolated.getUsername(), isolated.getPassword());
            long now = System.currentTimeMillis() / 1000;
            var status = new LogStatus(root);
            Files.writeString(root.resolve("retention"), now + " " + (now+3600) + " 0 0 0 0 0 0 0");
            assertThat(status.migrate(source)).isFalse();
            Files.writeString(root.resolve("file"), "file " + (now - now%3600) + " " + now + " " + now + " OK 0");
            Files.writeString(root.resolve("db"), "db " + (now - (now-300)%3600) + " " + now + " 0 DISABLED 0");
            assertThat(status.migrate(source)).isTrue();
        }
    }

    private static void setGlobal(String setting) throws Exception {
        var result = mysql.execInContainer("bash", "-c",
                "MYSQL_PWD=\"$MYSQL_ROOT_PASSWORD\" mysql -uroot -e 'SET GLOBAL " + setting + "'");
        assertThat(result.getExitCode()).isZero();
    }

    private void drift(LogStatus status, String change, String restore) throws Exception {
        var guard = new LogIndex(status, index, true);
        try {
            guard.inspect();
            assertThat(guard.ready()).isTrue();
            setGlobal(change);
            assertThat(status.migrate(db.getDataSource())).isFalse();
            guard.inspect();
            assertThat(guard.ready()).isFalse();
        } finally {
            setGlobal(restore);
            guard.close();
        }
    }

    @Test
    void migrationQueueTransitionsAndCapacity() throws Exception {
        assertThat(db.queryForObject("SELECT CURRENT_USER()", String.class)).isEqualTo("fit_service@%");
        assertThat(db.queryForObject("""
                SELECT COUNT(*) FROM information_schema.user_privileges
                WHERE privilege_type <> 'USAGE'""", Integer.class)).isZero();
        var status = new LogStatus(root);
        assertThat(status.migrate(db.getDataSource())).isFalse();
        long now = System.currentTimeMillis(), at = now / 1000;
        Files.writeString(root.resolve("retention"), at + " " + (at+3600) + " 720 0 0 0 0 0 0");
        assertThat(status.migrate(db.getDataSource())).isFalse();
        assertThat(db.queryForList("SHOW TABLES LIKE 'log_error_%'")).isEmpty();
        Files.writeString(root.resolve("retention"), at + " " + (at+3600) + " 0 0 0 0 0 0 0");
        Files.writeString(root.resolve("file"), "file " + (at - at%3600) + " " + at + " " + at + " OK 0");
        Files.writeString(root.resolve("db"), "db " + (at - (at-300)%3600) + " " + at + " 0 DISABLED 0");
        assertThat(status.migrate(db.getDataSource())).isFalse();
        Files.writeString(root.resolve("retention"), "recovery-v1 " + at + " " + (at+3600) + " 2592000 0 0 0 0 0 0");
        assertThat(status.migrate(db.getDataSource())).isTrue();
        assertThat(status.migrate(db.getDataSource())).isFalse();
        Files.createFile(root.resolve("db-required"));
        Files.writeString(root.resolve("db"), "db " + (at - (at-300)%3600) + " " + at + " " + at + " OK 0");
        assertThat(status.migrate(db.getDataSource())).isTrue();
        drift(status, "binlog_expire_logs_seconds=2591999", "binlog_expire_logs_seconds=2592000");
        drift(status, "binlog_expire_logs_auto_purge=OFF", "binlog_expire_logs_auto_purge=ON");
        drift(status, "general_log=ON", "general_log=OFF");
        drift(status, "slow_query_log=ON", "slow_query_log=OFF");
        var guard = new LogIndex(status, index, true);
        try {
            guard.inspect();
            assertThat(guard.ready()).isTrue();
            var lease = guard.requireReady();
            status.extraMigration = true;
            assertThat(status.migrate(db.getDataSource())).isFalse();
            org.assertj.core.api.Assertions.assertThatThrownBy(lease::requireExtra).isInstanceOf(IllegalStateException.class);
            status.extraMigration = false;
            var first = event("get.account","1.0.0",now);
            try (var requests = Executors.newFixedThreadPool(10)) {
                requests.submit(() -> guard.offer(first));
                for (int n=1; n<100; n++) requests.submit(() -> guard.offer(event("get.account","2.0.0",now)));
            }
            org.awaitility.Awaitility.await().atMost(30,TimeUnit.SECONDS).until(() ->
                    db.queryForObject("SELECT COUNT(*) FROM log_error_event",Integer.class) == 100);
            assertThat(index.append(first,lease)).isEqualTo(ErrorIndex.Saved.DUPLICATE);
            String group = first.fingerprint();
            var resolve = new ErrorIndex.Change(group,ErrorIndex.State.RESOLVED,100L);
            try (var updates = Executors.newFixedThreadPool(2)) {
                var one = updates.submit(() -> index.change(resolve,lease));
                var two = updates.submit(() -> index.change(resolve,lease));
                assertThat(one.get()).isNotEqualTo(two.get());
            }
            index.append(event("get.account","1.0.0",now),lease);
            var filter = new ErrorIndex.Filter(now-1,now+1,"SERVER","1.0.0","dev","IO",
                    "get.account",ErrorIndex.State.PENDING,1,1,null);
            var summary = (ErrorIndex.Summary) index.search(filter,System.currentTimeMillis()).rows().getFirst();
            assertThat(summary.total()).isEqualTo(101);
            assertThat(summary.matches()).isEqualTo(2);
            assertThat(index.change(new ErrorIndex.Change(group, ErrorIndex.State.IGNORED,102L),lease)).isTrue();
            index.append(event("get.account","1.0.0",now),lease);
            assertThat(db.queryForObject("SELECT state FROM log_error_group",String.class)).isEqualTo("IGNORED");
            var details = new ErrorIndex.Filter(now-1,now+1,null,null,null,null,null,null,2,50,group);
            assertThat(index.search(details,System.currentTimeMillis()).more()).isTrue();
            db.update("""
                    INSERT INTO log_error_group(fingerprint,first_ms,last_ms)
                    WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<999)
                    SELECT SHA2(i,256),1,1 FROM seq""");
            assertThat(index.append(event("private","dev",now),lease)).isEqualTo(ErrorIndex.Saved.FULL);
            db.update("UPDATE log_error_group SET empty_ms=1 WHERE occurrences=0 LIMIT 1");
            assertThat(index.append(event("private","dev",now),lease)).isEqualTo(ErrorIndex.Saved.OK);
            db.update("""
                    INSERT INTO log_error_event(event_key,fingerprint,started_ms,terminal_ms,written_ms,expires_ms,
                    source,route_key,site_key,error_type,reason_code)
                    SELECT MD5(CONCAT(a.fingerprint,b.fingerprint)),?,1,1,1,?,'SERVER','get.account','','IO','UNKNOWN'
                    FROM log_error_group a CROSS JOIN log_error_group b LIMIT 19897""",group,now+3600000);
            assertThat(index.append(event("get.account","dev",now),lease)).isEqualTo(ErrorIndex.Saved.EVICTED);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM log_error_event",Integer.class)).isEqualTo(20000);
            // 只重置自增值时必须先撤销证明，旧索引仍有数据也不可访问。
            Files.delete(root.resolve("retention"));
            assertThat(guard.ready()).isFalse();
            db.execute("CREATE TABLE fixture_account(id INT AUTO_INCREMENT PRIMARY KEY) AUTO_INCREMENT=90");
            db.execute("ALTER TABLE fixture_account AUTO_INCREMENT=1");
            db.update("INSERT INTO fixture_account VALUES(NULL)");
            assertThat(db.queryForObject("SELECT id FROM fixture_account",Integer.class)).isOne();
            var controller = new LogController(null,guard,index,null,status,true,true,"https://admin.test");
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.search(details))
                    .isInstanceOf(IllegalStateException.class);
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    index.change(new ErrorIndex.Change(group,ErrorIndex.State.RESOLVED,105L),lease))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(db.queryForObject("SELECT state FROM log_error_group WHERE fingerprint=?",
                    String.class,group)).isEqualTo("IGNORED");
        } finally {
            guard.close();
        }
        verifyExtra(status);
    }

    @Autowired com.example.fitapp.module.account.service.AccountService accounts;

    private void verifyExtra(LogStatus status) throws Exception {
        long now = System.currentTimeMillis(), at = now / 1000;
        var guard = new LogIndex(status, index, true);
        try {
            Files.createFile(root.resolve("extra-approved"));
            Files.writeString(root.resolve("retention"), "recovery-v1 " + at + " " + (at+3600) + " 2592000 0 0 0 0 0 0");
            status.extraMigration = true;
            assertThat(status.migrate(db.getDataSource())).isTrue();
            Files.createFile(root.resolve("audit-required"));
            Files.writeString(root.resolve("retention"), "auto-v1 " + at + " " + at + " " + (at+3600) + " " + at + " OK");
            guard.inspect();
            var lease = guard.requireReady();
            var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(ReportingTest.BODY);
            var client = ReportingTest.client();
            var sample = client.parse(json, now);
            db.update("UPDATE log_error_group SET empty_ms=1 WHERE occurrences=0 LIMIT 1");
            assertThat(index.append(sample, lease)).isEqualTo(ErrorIndex.Saved.EVICTED);
            client.previous = client.key;
            client.key = "b".repeat(64);
            assertThat(index.append(client.parse(json, now), lease)).isEqualTo(ErrorIndex.Saved.DUPLICATE);
            var filter = new ErrorIndex.Filter(now-1,now+1,"CLIENT",null,null,null,null,null,1,10,sample.fingerprint());
            assertThat(index.search(filter,System.currentTimeMillis()).rows()).hasSize(1);

            var hash = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode("fixture123");
            db.update("INSERT INTO user(id,username,password_hash,admin) VALUES(81,'actor',?,1),(82,'other',?,1)",hash,hash);
            com.example.fitapp.security.UserContext.setUserId(82L);
            index.audit(ErrorIndex.Action.STATUS, now, lease);
            com.example.fitapp.security.UserContext.setUserId(81L);
            var update = new ErrorIndex.Change(sample.fingerprint(), ErrorIndex.State.RESOLVED, 1L);
            db.execute("RENAME TABLE log_audit TO fixture_unavailable");
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> index.auditedChange(update,now,lease))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            db.execute("RENAME TABLE fixture_unavailable TO log_audit");
            assertThat(index.auditedChange(update,now,lease)).isTrue();
            var dto = new com.example.fitapp.module.account.dto.DeleteAccountDTO();
            dto.setUsername("actor");
            dto.setPassword("fixture123");
            accounts.delete(81L, dto);
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> index.audit(ErrorIndex.Action.STATUS,now,lease))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(db.queryForList("SELECT user_id FROM log_audit",Long.class)).containsExactly(82L);
        } finally {
            com.example.fitapp.security.UserContext.clear();
            guard.close();
        }
    }
}
