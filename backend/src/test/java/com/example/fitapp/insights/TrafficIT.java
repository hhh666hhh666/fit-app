package com.example.fitapp.insights;

import com.example.fitapp.security.JwtUtil;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=${traffic.test.url:jdbc:tc:mysql:8:///fit_traffic_it?serverTimezone=Asia/Shanghai}",
        "spring.datasource.driver-class-name=${traffic.test.driver:org.testcontainers.jdbc.ContainerDatabaseDriver}",
        "spring.datasource.username=root", "spring.datasource.password=",
        "FITAPP_JWT_SECRET=isolated-test-fixture-key-for-traffic-integration-only"})
@AutoConfigureMockMvc
@Transactional
class TrafficIT {
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    @Autowired JwtUtil jwt;
    @Autowired org.apache.ibatis.session.SqlSession session;

    @org.junit.jupiter.api.BeforeAll
    static void prepareLogTables(@Autowired javax.sql.DataSource source) {
        org.flywaydb.core.Flyway.configure().dataSource(source)
                .locations("classpath:db/log-index", "classpath:db/log-extra")
                .table("flyway_log_history").baselineOnMigrate(true).baselineVersion("0").load().migrate();
    }

    @Test
    void invalidDatesAndUnreadableBodiesAreClientErrors() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin) VALUES(80,'space_owner','x',1)");
        String auth = "Bearer " + jwt.generateToken(80L, 0);
        String path = "/api/admin/space/";
        mvc.perform(post(path + "preview").header("Authorization", auth).contentType("application/json")
                .content("""
                        {"category":"TRAFFIC","before":"2025-02-29"}
                        """)).andExpect(jsonPath("$.code").value(400));
        for (String action : java.util.List.of("preview", "clean")) {
            mvc.perform(post(path + action).header("Authorization", auth).contentType("application/json")
                    .content("{")).andExpect(jsonPath("$.code").value(400));
        }
        assertThat(db.queryForObject("SELECT COUNT(*) FROM traffic_event WHERE result_code=400", Integer.class))
                .isEqualTo(3);
    }

    @Test
    void performanceExcludesSpaceAndKeepsBusinessRequests() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin) VALUES(81,'stats_owner','x',1)");
        for (String action : java.util.List.of("GET /api/admin/space", "HEAD /api/admin/space",
                "POST /api/admin/space/preview",
                "POST /api/admin/space/clean", "GET /api/account")) {
            db.update("INSERT INTO traffic_event(happened,kind,ip,action,result_code) VALUES(?,'API','',?,0)",
                    TrafficMonitor.now(), action);
        }
        mvc.perform(get("/api/admin/analytics/performance").header("Authorization", "Bearer " + jwt.generateToken(81L, 0)))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].action").value("GET /api/account"));
    }

    @Test
    void logsCanBeClearedSeparatelyWithoutDeletingActiveGroups() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin) VALUES(79,'reviewer','x',1)");
        db.update("INSERT INTO log_error_group(fingerprint,first_ms,last_ms) VALUES('a',1,1),('b',1,1)");
        db.update("""
                INSERT INTO log_error_event(event_key,fingerprint,started_ms,terminal_ms,written_ms,expires_ms,
                    source,route_key,site_key,error_type,reason_code)
                VALUES ('event','a',1,1,1,1,'SERVER','private','','IO','UNKNOWN')
                """);
        db.update("INSERT INTO log_audit VALUES ('old',79,'STATUS','OK',1,1,1)");
        String auth = "Bearer " + jwt.generateToken(79L, 0);
        for (String category : java.util.List.of("EMPTY_GROUPS", "AUDIT", "ERRORS", "EMPTY_GROUPS")) {
            var response = mvc.perform(post("/api/admin/space/preview").header("Authorization",auth)
                    .contentType("application/json").content("""
                            {"category":"%s","before":"2020-01-01"}
                            """.formatted(category)))
                    .andExpect(jsonPath("$.data.count").value(1)).andReturn().getResponse();
            String ticket = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response.getContentAsByteArray())
                    .at("/data/ticket").asText();
            mvc.perform(post("/api/admin/space/clean").header("Authorization",auth)
                    .contentType("application/json").content("""
                            {"ticket":"%s","confirmation":"永久删除"}
                            """.formatted(ticket))).andExpect(jsonPath("$.data.removed").value(1));
        }
        assertThat(db.queryForList("SELECT * FROM log_audit")).isEmpty();
        assertThat(db.queryForList("SELECT * FROM log_error_group")).isEmpty();
        assertThat(db.queryForObject("SELECT admin FROM user WHERE id=79", Boolean.class)).isTrue();
    }

    @Test
    void cleanupOnlyRemovesPreviewedHistoryOnceForSameAdmin() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin) VALUES(76,'regular','x',0),(77,'admin','x',1),(78,'second','x',1)");
        var insert = "INSERT INTO traffic_event(happened,kind,ip,action,result_code) VALUES(?,'API','','fixture',0)";
        db.update(insert, "2020-01-01");
        db.update(insert, "2021-01-01");
        String url = "/api/admin/space/";
        var admin = "Bearer " + jwt.generateToken(77L, 0);
        var body = """
                {"category":"TRAFFIC","before":"2021-01-01"}
                """;
        for (String table : java.util.List.of("user","trash_item","ip_block","workout","uploads","backup")) {
            mvc.perform(post(url+"preview").header("Authorization", admin)
                    .contentType("application/json").content(body.replace("TRAFFIC",table)))
                    .andExpect(jsonPath("$.code").value(400));
        }
        var preview = mvc.perform(post(url+"preview").header("Authorization", admin)
                .contentType("application/json").content(body))
                .andExpect(jsonPath("$.data.count").value(1)).andReturn();
        var ticket = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(preview.getResponse().getContentAsByteArray()).at("/data/ticket").asText();
        String confirm = """
                {"ticket":"%s","confirmation":"永久删除"}
                """.formatted(ticket);
        for (long id : new long[]{76,78}) {
            mvc.perform(post(url+"clean").header("Authorization","Bearer " + jwt.generateToken(id, 0))
                    .contentType("application/json").content(confirm))
                    .andExpect(jsonPath("$.code").value(id == 76 ? 403 : 409));
        }
        db.update(insert, "2019-01-01");
        mvc.perform(post(url+"clean").header("Authorization",admin).contentType("application/json")
                .content(confirm.replace("永久删除",""))).andExpect(jsonPath("$.code").value(409));
        mvc.perform(post(url+"clean").header("Authorization",admin).contentType("application/json")
                .content(confirm)).andExpect(jsonPath("$.data.removed").value(1));
        mvc.perform(post(url+"clean").header("Authorization",admin).contentType("application/json")
                .content(confirm)).andExpect(jsonPath("$.code").value(409));
        assertThat(db.queryForList("SELECT YEAR(happened) FROM traffic_event WHERE action='fixture' ORDER BY id",
                Integer.class)).containsExactly(2021,2019);
    }

    @Test
    void spaceRequiresAdminAndOnlyShowsCurrentSchema() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin) VALUES(76,'member','x',0),(77,'owner','x',1)");
        String path = "/api/admin/space";
        mvc.perform(get(path)).andExpect(jsonPath("$.code").value(401));
        mvc.perform(get(path).header("Authorization", "Bearer " + jwt.generateToken(76L, 0)))
                .andExpect(jsonPath("$.code").value(403));
        mvc.perform(get(path).header("Authorization", "Bearer " + jwt.generateToken(77L, 0)))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.data.tables[?(@.name == 'traffic_event')].dataBytes").isNotEmpty())
                .andExpect(jsonPath("$.data.tables[?(@.name == 'global_grants')]").isEmpty());
    }

    @Test
    void firstReportAndRefreshExcludeAccountsRegisteredBeforeCollection() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin,created_at) VALUES(73,'early','x',1,?)",
                TrafficMonitor.now().minusDays(10));
        String auth = "Bearer " + jwt.generateToken(73L, 0);
        assertThat(db.queryForObject("SELECT COUNT(*) FROM traffic_event", Long.class)).isZero();
        // 第一次请求完成后会写入首条事件，刷新仍然没有可观察的新用户。
        for (int i = 0; i < 2; i++) {
            mvc.perform(get("/api/admin/analytics").header("Authorization", auth))
                    .andExpect(jsonPath("$.data.retention[0].offset").value(1))
                    .andExpect(jsonPath("$.data.retention[0].eligible").value(0))
                    .andExpect(jsonPath("$.data.retention[0].returned").value(0))
                    .andExpect(jsonPath("$.data.retention[1].offset").value(7))
                    .andExpect(jsonPath("$.data.retention[1].eligible").value(0))
                    .andExpect(jsonPath("$.data.retention[1].returned").value(0));
        }
    }

    @Test
    void viewsRetentionAndRevocation() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin,created_at) VALUES(71,'fixture','x',1,?)",
                TrafficMonitor.now().minusDays(9));
        String auth = "Bearer " + jwt.generateToken(71L, 0);
        String view = """
                {"visitor":"0123456789abcdef0123456789abcdef","page":"pages/home/index",
                 "zone":"Asia/Shanghai","source":"","pulse":false}
                """;
        for (String body : new String[]{view, view, view.replace("false","true")}) {
            mvc.perform(post("/api/traffic/view").header("Authorization", auth)
                    .contentType("application/json").content(body)).andExpect(jsonPath("$.code").value(0));
        }
        db.update("""
                INSERT INTO traffic_event(happened,kind,ip,user_id,action,result_code,visitor)
                VALUES(?,'VIEW','192.0.2.7',71,'首页',0,'0123456789abcdef0123456789abcdef')
                """, TrafficMonitor.now().minusDays(8));
        db.update("INSERT INTO traffic_event(happened,kind,ip,action,result_code) VALUES(?,'API','','init',0)",
                TrafficMonitor.now().minusDays(10));
        mvc.perform(get("/api/admin/analytics").header("Authorization", auth))
                .andExpect(jsonPath("$.data.trend[29].pv").value(2))
                .andExpect(jsonPath("$.data.visitors").value(1))
                .andExpect(jsonPath("$.data.online").value(1))
                .andExpect(jsonPath("$.data.retention[0].returned").value(1))
                .andExpect(jsonPath("$.data.retention[1].returned").value(0));
        db.update("UPDATE user SET admin=0 WHERE id=71");
        // 多个 MockMvc 请求共享测试事务，清除上个请求的 MyBatis 一级缓存。
        session.clearCache();
        mvc.perform(get("/api/admin/analytics").header("Authorization", auth))
                .andExpect(jsonPath("$.code").value(403));
        db.update("DELETE FROM user WHERE id=71");
        assertThat(db.queryForObject("SELECT COUNT(*) FROM traffic_event WHERE user_id=71", Long.class)).isZero();
    }

    @Test
    void blacklistIsEnforcedBeforeLoginAndAudited() throws Exception {
        db.update("INSERT INTO user(id,username,password_hash,admin) VALUES(72,'fixture2','x',1)");
        String auth = "Bearer " + jwt.generateToken(72L, 0);
        String path = "/api/admin/security/block";
        String body = "{\"ip\":\"192.0.2.3\",\"blocked\":true}";
        mvc.perform(post(path).contentType("application/json").content(body))
                .andExpect(jsonPath("$.code").value(401));
        mvc.perform(post(path).header("Authorization", auth).contentType("application/json")
                .content(body.replace("192.0.2.3","127.0.0.1"))).andExpect(jsonPath("$.code").value(400));
        mvc.perform(post(path).header("Authorization", auth).contentType("application/json")
                .content(body.replace("192.0.2.3", " 192.0.2.3 "))).andExpect(jsonPath("$.code").value(0));
        mvc.perform(post("/api/admin/security/query").header("Authorization", auth)
                .contentType("application/json").content("{\"tab\":\"blocks\",\"ip\":\" 192.0.2.3 \"}"))
                .andExpect(jsonPath("$.data.rows[0].ip").value("192.0.2.3"));
        mvc.perform(post("/api/admin/security/query").header("Authorization", auth)
                .contentType("application/json").content("{\"tab\":\"alerts\"}"))
                .andExpect(jsonPath("$.code").value(400));
        mvc.perform(post("/api/auth/login").with(req -> { req.setRemoteAddr("192.0.2.3"); return req; }))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/security/query").header("Authorization", auth)
                .contentType("application/json").content("{\"tab\":\"alerts\",\"days\":7}"))
                .andExpect(jsonPath("$.data.rows[0].ip").value("192.0.2.3"))
                .andExpect(header().string("Cache-Control","no-store"));
        mvc.perform(post(path).header("Authorization", auth).contentType("application/json")
                .content(body.replace("true","false"))).andExpect(jsonPath("$.code").value(0));
        assertThat(db.queryForObject("SELECT COUNT(*) FROM ip_block", Long.class)).isZero();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM traffic_event WHERE target_ip='192.0.2.3'", Long.class))
                .isEqualTo(2);
    }
}
