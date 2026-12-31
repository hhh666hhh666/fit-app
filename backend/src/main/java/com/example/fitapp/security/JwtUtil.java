package com.example.fitapp.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

@Slf4j
@Component
public class JwtUtil {

    /**
     * 配置文件里的兜底默认值。它随仓库一起被看见，等于一把公开的钥匙，
     * 谁都能拿它签发任意 userId 的 token，绝不能真正用于签名。
     */
    private static final String INSECURE_DEFAULT_SECRET = "fitapp-default-jwt-secret-please-replace-in-production-0123456789abcdef";

    private final SecretKey key;
    private final long expireMillis;

    public JwtUtil(@Value("${FITAPP_JWT_SECRET}") String secret,
                   @Value("${FITAPP_JWT_EXPIRE_DAYS:7}") long expireDays) {
        this.key = Keys.hmacShaKeyFor(resolveSecret(secret).getBytes(StandardCharsets.UTF_8));
        this.expireMillis = expireDays * 24 * 60 * 60 * 1000L;
    }

    /**
     * 没配 JWT 密钥时不能直接用那个公开的默认值签名，改为每次启动随机生成一把：
     * 安全性兜住了，代价只是重启后需要重新登录。（仅影响本机开发；容器里由 .env 注入真实密钥。）
     */
    private String resolveSecret(String secret) {
        if (!INSECURE_DEFAULT_SECRET.equals(secret)) {
            return secret;
        }
        String random = UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID();
        log.warn("JWT_DEFAULT_SECRET");
        return random;
    }

    /** 令牌里的版本号字段名（ADR 0050）。 */
    private static final String CLAIM_TOKEN_VERSION = "tv";

    /** 解析结果：用户 id ＋ 签发时的令牌版本（老令牌没有版本，按 0）。 */
    public record TokenClaims(Long userId, int tokenVersion, String updateEpoch, long expiresAtMillis) {
    }

    public String generateToken(Long userId, Integer tokenVersion) {
        return generateToken(userId, tokenVersion, null);
    }

    /** 只有密码登录能附加更新认证代次。注册、改密换发继续调用两参数方法。 */
    public String generateToken(Long userId, Integer tokenVersion, String updateEpoch) {
        Date now = new Date();
        return Jwts.builder()
                .subject(String.valueOf(userId))
                .claim(CLAIM_TOKEN_VERSION, tokenVersion == null ? 0 : tokenVersion)
                .claim("updateEpoch", updateEpoch)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + expireMillis))
                .signWith(key)
                .compact();
    }

    public long getExpireMillis() {
        return expireMillis;
    }

    /**
     * 解析 token，失败返回 null。
     */
    public TokenClaims parseToken(String token) {
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            Number tv = claims.get(CLAIM_TOKEN_VERSION, Number.class);
            return new TokenClaims(Long.valueOf(claims.getSubject()), tv == null ? 0 : tv.intValue(),
                    claims.get("updateEpoch") instanceof String epoch ? epoch : null,
                    claims.getExpiration() == null ? 0 : claims.getExpiration().getTime());
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("JWT_REJECTED");
            return null;
        }
    }
}
