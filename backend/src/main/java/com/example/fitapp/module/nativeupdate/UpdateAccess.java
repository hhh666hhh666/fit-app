package com.example.fitapp.module.nativeupdate;

import com.example.fitapp.security.JwtUtil.TokenClaims;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HexFormat;

import static com.example.fitapp.module.nativeupdate.StrictJson.require;

@Component
final class UpdateAccess {
    // 不用 MyBatis 的参数或结果日志。部署时另核对逐表授权全清单，旧库级账号在此也必须失败。
    private static final String CHECK = """
            SELECT u.token_version, g.grant_id, g.auth_epoch,
                   CURRENT_USER()='fit_service@%' AND DATABASE()='fit_app' AND CURRENT_ROLE()='NONE'
                   AND NOT EXISTS (SELECT 1 FROM information_schema.user_privileges WHERE privilege_type<>'USAGE')
                   AND NOT EXISTS (SELECT 1 FROM information_schema.schema_privileges)
                   AND NOT EXISTS (SELECT 1 FROM information_schema.column_privileges)
                   AND NOT EXISTS (SELECT 1 FROM information_schema.table_privileges
                       WHERE is_grantable='YES' OR privilege_type NOT IN ('SELECT','INSERT','UPDATE','DELETE')
                          OR table_name='native_update_grant' AND privilege_type<>'SELECT'
                          OR table_name LIKE 'flyway%')
              FROM `user` u LEFT JOIN native_update_grant g ON g.user_id=u.id WHERE u.id=?
            """;

    private final JdbcTemplate db;

    UpdateAccess(JdbcTemplate db) { this.db = db; }

    enum Decision { ALLOWED, LOGIN, DENIED }

    Decision check(TokenClaims claims, UpdateChannel.Snapshot state) {
        if (claims == null || !state.epoch().equals(claims.updateEpoch())
                || claims.expiresAtMillis() <= System.currentTimeMillis()) return Decision.LOGIN;
        return db.execute((ConnectionCallback<Decision>) connection -> {
            try (var query = connection.prepareStatement(CHECK)) {
                query.setLong(1, claims.userId());
                query.setQueryTimeout(3);
                try (var row = query.executeQuery()) {
                    if (!row.next() || row.getInt(1) != claims.tokenVersion()) return Decision.LOGIN;
                    require(row.getBoolean(4));
                    var grant = row.getBytes(2);
                    if (grant == null || !state.epoch().equals(HexFormat.of().formatHex(row.getBytes(3)))
                            || !state.audience().contains(HexFormat.of().formatHex(grant))) return Decision.DENIED;
                    return Decision.ALLOWED;
                }
            }
        });
    }
}
