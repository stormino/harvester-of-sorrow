package com.github.stormino.service.auth;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Personal API tokens: {@code hos_} plus 32 random bytes (base64url). Only their SHA-256 is stored
 * (they are long and random, so a slow hash adds nothing); the token is shown once, when created.
 * A token acts as the user who created it.
 */
@Slf4j
@Service
public class ApiTokenService {

    public static final String PREFIX = "hos_";
    static final int MAX_PER_USER = 20;
    private static final Duration TOUCH_EVERY = Duration.ofMinutes(5);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public ApiTokenService(JdbcClient jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    ApiTokenService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** A token as listed (never the token itself). */
    public record TokenInfo(String id, String name, String hint, Instant createdAt, Instant lastUsedAt) {
    }

    /** A new token: {@code token} is the only time it is available. */
    public record Created(TokenInfo info, String token) {
    }

    public List<TokenInfo> list(String user) {
        return jdbc.sql("SELECT id, name, hint, created_at, last_used_at FROM api_token WHERE user_name = :u ORDER BY created_at")
                .param("u", user)
                .query((rs, i) -> new TokenInfo(rs.getString(1), rs.getString(2), rs.getString(3),
                        Instant.parse(rs.getString(4)), rs.getString(5) == null ? null : Instant.parse(rs.getString(5))))
                .list();
    }

    /**
     * @throws IllegalArgumentException for a blank or too long name, or too many tokens
     */
    public Created create(String user, String name) {
        String label = name == null ? "" : name.strip();
        if (label.isEmpty() || label.length() > 80) {
            throw new IllegalArgumentException("Give the token a name (up to 80 characters)");
        }
        if (list(user).size() >= MAX_PER_USER) {
            throw new IllegalArgumentException("At most " + MAX_PER_USER + " tokens per user: revoke one first");
        }
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String id = UUID.randomUUID().toString();
        String hint = token.substring(token.length() - 4);
        Instant now = clock.instant();
        jdbc.sql("INSERT INTO api_token (id, user_name, name, token_hash, hint, created_at) VALUES (:id, :u, :n, :h, :hint, :at)")
                .param("id", id).param("u", user).param("n", label).param("h", hash(token)).param("hint", hint)
                .param("at", now.toString())
                .update();
        log.info("API token '{}' created for {}", label, user);
        return new Created(new TokenInfo(id, label, hint, now, null), token);
    }

    /** @return whether the user had that token */
    public boolean revoke(String user, String id) {
        boolean gone = jdbc.sql("DELETE FROM api_token WHERE id = :id AND user_name = :u")
                .param("id", id).param("u", user).update() > 0;
        if (gone) {
            log.info("API token {} of {} revoked", id, user);
        }
        return gone;
    }

    /** The user a token acts as, or empty when it is unknown (or revoked). */
    public Optional<String> authenticate(String token) {
        if (token == null || !token.startsWith(PREFIX) || token.length() > 200) {
            return Optional.empty();
        }
        String h = hash(token);
        record Row(String user, String lastUsed) {
        }
        Optional<Row> row = jdbc.sql("SELECT user_name, last_used_at FROM api_token WHERE token_hash = :h")
                .param("h", h)
                .query((rs, i) -> new Row(rs.getString(1), rs.getString(2)))
                .optional();
        row.ifPresent(r -> {
            Instant now = clock.instant();
            if (r.lastUsed() == null || Instant.parse(r.lastUsed()).isBefore(now.minus(TOUCH_EVERY))) {
                jdbc.sql("UPDATE api_token SET last_used_at = :at WHERE token_hash = :h")
                        .param("at", now.toString()).param("h", h).update();
            }
        });
        return row.map(Row::user);
    }

    static String hash(String token) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
