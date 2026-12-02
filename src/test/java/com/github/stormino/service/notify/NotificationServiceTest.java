package com.github.stormino.service.notify;

import com.github.stormino.api.ApiException;
import com.github.stormino.model.DownloadStatus;
import com.github.stormino.model.DownloadTask;
import com.github.stormino.service.DownloadFinishedEvent;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NotificationServiceTest {

    MockWebServer ntfy;
    final ObjectMapper json = new ObjectMapper();
    final List<JsonNode> sent = new CopyOnWriteArrayList<>();
    final AtomicInteger failing = new AtomicInteger();
    final Map<String, DownloadTask> tasks = new HashMap<>();
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-02T12:00:00Z"));
    final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now.get(); }
    };
    JdbcClient jdbc;
    NotificationService service;

    @BeforeEach
    void setUp(@TempDir Path dir) throws Exception {
        ntfy = new MockWebServer();
        ntfy.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest r) {
                if (failing.get() > 0) {
                    failing.decrementAndGet();
                    return new MockResponse().setResponseCode(503).setBody("busy");
                }
                sent.add(json.readTree(r.getBody().readUtf8()));
                return new MockResponse().setBody("{}");
            }
        });
        ntfy.start();
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dir.resolve("t.db"));
        jdbc = JdbcClient.create(ds);
        for (String stmt : Files.readString(Path.of("src/main/resources/db/migration/V14__notifications.sql")).split(";")) {
            if (!stmt.replaceAll("(?m)--.*$", "").isBlank()) {
                jdbc.sql(stmt).update();
            }
        }
        service = new NotificationService(jdbc, new NtfyClient(new OkHttpClient(), json, ntfy.url("/")), "https://ntfy.sh/",
                "https://hos.example/", id -> Optional.ofNullable(tasks.get(id)), clock);
    }

    @AfterEach
    void tearDown() throws Exception {
        ntfy.shutdown();
    }

    void on(String user, List<Notice.Kind> kinds, String from, String to) {
        service.update(user, new NotificationService.Update(true, kinds, from, to));
    }

    @Test
    void everyUserGetsARandomTopicAndStartsOff() {
        NotificationService.Settings a = service.settings("ann");
        NotificationService.Settings b = service.settings("bob");
        assertFalse(a.enabled());
        assertTrue(a.topic().matches("hos-[a-z0-9]{22}"));
        assertFalse(a.topic().equals(b.topic()));
        assertEquals("https://ntfy.sh/" + a.topic(), a.subscribeUrl());
        assertEquals(List.of(Notice.Kind.values()), a.events());
        assertEquals(a.topic(), service.settings("ann").topic(), "kept");
        assertFalse(a.topic().equals(service.changeTopic("ann").topic()));
    }

    @Test
    void settingsAreChecked() {
        NotificationService.Settings s = service.update("ann", new NotificationService.Update(true, List.of(Notice.Kind.FAILED), "7:30", "23:00"));
        assertEquals("07:30", s.quietFrom());
        assertEquals(List.of(Notice.Kind.FAILED), s.events());
        assertThrows(ApiException.class, () -> service.update("ann", new NotificationService.Update(true, List.of(), "23:00", null)));
        assertThrows(ApiException.class, () -> service.update("ann", new NotificationService.Update(true, List.of(), "late", "early")));
    }

    @Test
    void aSingleNoticeIsSentAsItIs() {
        on("ann", List.of(Notice.Kind.AVAILABLE), null, null);
        service.onNotice(new Notice("ann", Notice.Kind.AVAILABLE, "Dune can now be downloaded", "Found on VixSrc.",
                "https://img/dune.jpg", "/watchlist"));
        service.onNotice(new Notice("bob", Notice.Kind.AVAILABLE, "Not for ann", null, null, null));
        service.flush();
        assertEquals(1, sent.size());
        JsonNode m = sent.getFirst();
        assertEquals(service.settings("ann").topic(), m.path("topic").asString());
        assertEquals("Dune can now be downloaded", m.path("title").asString());
        assertEquals("Found on VixSrc.", m.path("message").asString());
        assertEquals("https://hos.example/watchlist", m.path("click").asString());
        assertEquals("https://img/dune.jpg", m.path("attach").asString());
        assertEquals("sparkles", m.path("tags").path(0).asString());
        service.flush();
        assertEquals(1, sent.size(), "sent once");
    }

    @Test
    void severalNoticesBecomeOneMessage() {
        on("ann", List.of(Notice.Kind.DOWNLOADED, Notice.Kind.FAILED), null, null);
        on("bob", List.of(Notice.Kind.FAILED), null, null);
        for (int e = 5; e <= 7; e++) {
            DownloadTask t = DownloadTask.builder().contentType(DownloadTask.ContentType.TV).title("Silo").season(2).episode(e)
                    .episodeName("Ep " + e).build();
            tasks.put(t.getId(), t);
            service.onDownloadFinished(new DownloadFinishedEvent(t.getId(), DownloadStatus.COMPLETED, "/x"));
        }
        service.flush();
        assertEquals(1, sent.size(), "bob wants failures only");
        JsonNode m = sent.getFirst();
        assertEquals("3 downloads finished", m.path("title").asString());
        assertEquals("• Silo S02E05 downloaded\n• Silo S02E06 downloaded\n• Silo S02E07 downloaded", m.path("message").asString());
        assertEquals("https://hos.example/downloads", m.path("click").asString());
        assertTrue(m.path("attach").isMissingNode());

        DownloadTask failed = DownloadTask.builder().contentType(DownloadTask.ContentType.MOVIE).title("Dune").year(2021).build();
        failed.setErrorMessage("Playlist not found");
        tasks.put(failed.getId(), failed);
        service.onDownloadFinished(new DownloadFinishedEvent(failed.getId(), DownloadStatus.FAILED, null));
        service.onDownloadFinished(new DownloadFinishedEvent(failed.getId(), DownloadStatus.CANCELLED, null));
        service.flush();
        assertEquals(3, sent.size(), "one each for ann and bob; cancels say nothing");
        assertEquals("Download failed: Dune (2021)", sent.get(1).path("title").asString());
        assertEquals("Playlist not found", sent.get(1).path("message").asString());
    }

    @Test
    void quietHoursHoldNoticesUntilTheyEnd() {
        on("ann", List.of(Notice.Kind.values()), "23:00", "08:00");
        now.set(Instant.parse("2026-12-02T23:30:00Z"));
        service.onNotice(new Notice(null, Notice.Kind.DUB, "Phony S01E01 now has Italian audio", null, null, "/library"));
        service.onNotice(new Notice("ann", Notice.Kind.LISTS, "Dune added to your watchlist", "New on X: Dune", null, "/watchlist"));
        service.flush();
        assertTrue(sent.isEmpty());
        now.set(Instant.parse("2026-12-03T08:00:00Z"));
        service.flush();
        assertEquals(1, sent.size());
        assertEquals("2 updates from HoS", sent.getFirst().path("title").asString());
        assertEquals("https://hos.example/", sent.getFirst().path("click").asString(), "different places: the home page");
        assertEquals(List.of("it", "bookmark_tabs"), json.convertValue(sent.getFirst().path("tags"), List.class));
    }

    @Test
    void whatNtfyRefusesIsTriedAgainForADay() {
        on("ann", List.of(Notice.Kind.FAILED), null, null);
        service.onNotice(new Notice(null, Notice.Kind.FAILED, "Download failed: X", null, null, null));
        failing.set(1);
        service.flush();
        assertTrue(sent.isEmpty());
        service.flush();
        assertEquals(1, sent.size(), "next minute");
        assertNull(sent.getFirst().path("click").asString(null));

        service.onNotice(new Notice(null, Notice.Kind.FAILED, "Download failed: Y", null, null, null));
        failing.set(100);
        now.set(now.get().plus(Duration.ofHours(25)));
        service.flush();
        failing.set(0);
        service.flush();
        assertEquals(1, sent.size(), "dropped after a day");
    }

    @Test
    void turnedOffOrNotWantedMeansNothing() {
        service.settings("ann");
        service.onNotice(new Notice(null, Notice.Kind.DOWNLOADED, "X downloaded", null, null, null));
        on("bob", List.of(Notice.Kind.FAILED), null, null);
        service.onNotice(new Notice(null, Notice.Kind.DOWNLOADED, "Y downloaded", null, null, null));
        service.flush();
        assertTrue(sent.isEmpty());
    }

    @Test
    void aTestIsSentAtOnce() {
        service.test("ann");
        assertEquals("HoS notifications work", sent.getFirst().path("title").asString());
        assertEquals("https://hos.example/settings", sent.getFirst().path("click").asString());
        failing.set(1);
        ApiException e = assertThrows(ApiException.class, () -> service.test("ann"));
        assertEquals(502, e.getStatus().value());
    }
}
