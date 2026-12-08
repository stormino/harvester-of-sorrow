package com.github.stormino.service.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiTokenServiceTest {

    JdbcClient jdbc;
    ApiTokenService service;

    @BeforeEach
    void setUp(@TempDir Path dir) throws Exception {
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dir.resolve("t.db"));
        jdbc = JdbcClient.create(ds);
        for (String stmt : Files.readString(Path.of("src/main/resources/db/migration/V15__api_tokens.sql")).split(";")) {
            if (!stmt.replaceAll("(?m)--.*$", "").isBlank()) {
                jdbc.sql(stmt).update();
            }
        }
        service = new ApiTokenService(jdbc, Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void aTokenActsAsItsUserUntilRevoked() {
        ApiTokenService.Created c = service.create("anna", " laptop ");
        assertTrue(c.token().startsWith("hos_"));
        assertEquals("laptop", c.info().name());
        assertEquals(c.token().substring(c.token().length() - 4), c.info().hint());

        assertEquals(Optional.of("anna"), service.authenticate(c.token()));
        assertEquals(Optional.empty(), service.authenticate(c.token() + "x"));
        assertEquals(Optional.empty(), service.authenticate("nope"));
        assertEquals(Optional.empty(), service.authenticate(null));

        String stored = jdbc.sql("SELECT token_hash FROM api_token").query(String.class).single();
        assertNotEquals(c.token(), stored, "only a hash is kept");
        assertEquals(ApiTokenService.hash(c.token()), stored);

        assertEquals(Instant.parse("2026-12-08T10:00:00Z"), service.list("anna").get(0).lastUsedAt());
        assertTrue(service.list("bob").isEmpty());

        assertFalse(service.revoke("bob", c.info().id()), "not bob's");
        assertTrue(service.revoke("anna", c.info().id()));
        assertEquals(Optional.empty(), service.authenticate(c.token()));
    }

    @Test
    void namesAndLimits() {
        assertThrows(IllegalArgumentException.class, () -> service.create("anna", " "));
        assertThrows(IllegalArgumentException.class, () -> service.create("anna", "x".repeat(81)));
        for (int i = 0; i < ApiTokenService.MAX_PER_USER; i++) {
            service.create("anna", "t" + i);
        }
        assertThrows(IllegalArgumentException.class, () -> service.create("anna", "one more"));
        assertNull(service.list("anna").get(0).lastUsedAt());
        assertNotEquals(service.create("bob", "a").token(), service.create("bob", "b").token());
    }
}
