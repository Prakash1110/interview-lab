package com.example.interview;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class AuthSessions {
    static final String ISSUER = "interview-lab";
    private static final Duration SESSION_LIFETIME = Duration.ofDays(7);
    private static final Duration ACCESS_LIFETIME = Duration.ofMinutes(15);
    private final SecureRandom random = new SecureRandom();
    private final JdbcClient db;
    private final JwtEncoder encoder;

    AuthSessions(JdbcClient db, JwtEncoder encoder) {
        this.db = db;
        this.encoder = encoder;
    }

    record Access(UUID id, String email, String name, String accessToken, long expiresIn) {}
    record Login(Access access, String refreshToken, Duration remaining) {}

    Login start(UUID accountId, String email, String name, String previousToken) {
        revoke(previousToken);
        db.sql("DELETE FROM auth_sessions WHERE expires_at <= CURRENT_TIMESTAMP").update();
        UUID sessionId = UUID.randomUUID();
        String token = newRefreshToken();
        db.sql("INSERT INTO auth_sessions (id, account_id, refresh_hash, expires_at) VALUES (?, ?, ?, ?)")
                .params(sessionId, accountId, hash(token), OffsetDateTime.now(ZoneOffset.UTC).plus(SESSION_LIFETIME))
                .update();
        return new Login(issue(sessionId, accountId, email, name), token, SESSION_LIFETIME);
    }

    @Transactional
    Login refresh(String token) {
        if (token.isBlank()) throw signInRequired();
        String replacement = newRefreshToken();
        String replacementHash = hash(replacement);
        // The conditional write admits one request per cookie, even across server instances.
        int rotated = db.sql("""
                UPDATE auth_sessions SET refresh_hash = ?
                WHERE refresh_hash = ? AND expires_at > CURRENT_TIMESTAMP
                """).params(replacementHash, hash(token)).update();
        if (rotated != 1) throw signInRequired();

        return db.sql("""
                SELECT s.id, s.account_id, s.expires_at, u.email, u.display_name FROM auth_sessions s
                JOIN app_users u ON u.id = s.account_id
                WHERE s.refresh_hash = ?
                """)
                .param(replacementHash)
                .query((rs, index) -> {
                    Instant end = rs.getObject("expires_at", OffsetDateTime.class).toInstant();
                    Duration remaining = Duration.between(Instant.now(), end);
                    if (remaining.toSeconds() < 1) throw signInRequired();
                    var access = issue(rs.getObject("id", UUID.class),
                            rs.getObject("account_id", UUID.class), rs.getString("email"), rs.getString("display_name"));
                    return new Login(access, replacement, remaining);
                }).single();
    }

    private static ResponseStatusException signInRequired() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please sign in again.");
    }

    private String newRefreshToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    void revoke(String token) {
        if (!token.isEmpty()) {
            db.sql("DELETE FROM auth_sessions WHERE refresh_hash = ?").param(hash(token)).update();
        }
    }

    OAuth2TokenValidatorResult validateSession(Jwt jwt) {
        boolean active = db.sql("""
                SELECT EXISTS (SELECT 1 FROM auth_sessions
                  WHERE id = ? AND account_id = ? AND expires_at > CURRENT_TIMESTAMP)
                """)
                .params(UUID.fromString(jwt.getClaimAsString("sid")), UUID.fromString(jwt.getSubject()))
                .query(Boolean.class).single();
        return active ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }

    private Access issue(UUID sessionId, UUID accountId, String email, String name) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(ISSUER).subject(accountId.toString())
                .claim("sid", sessionId.toString()).issuedAt(now).expiresAt(now.plus(ACCESS_LIFETIME)).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String jwt = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new Access(accountId, email, name, jwt, ACCESS_LIFETIME.toSeconds());
    }

    private static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
