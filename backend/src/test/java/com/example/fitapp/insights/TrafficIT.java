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
