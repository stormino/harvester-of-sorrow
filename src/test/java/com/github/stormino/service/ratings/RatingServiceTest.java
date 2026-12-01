package com.github.stormino.service.ratings;

import com.github.stormino.model.DownloadTask.ContentType;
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
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RatingServiceTest {

    static final String MATRIX = """
            {"title": "The Matrix", "ratings": [
              {"source": "imdb", "value": 8.7, "score": 87, "votes": 2100000},
              {"source": "tomatoes", "value": 83, "score": 83, "votes": 160},
              {"source": "popcorn", "value": 85, "score": 85, "votes": 250000},
              {"source": "metacritic", "value": 73, "score": 73, "votes": 35}
            ]}""";

    MockWebServer server;
    AtomicInteger calls = new AtomicInteger();
    AtomicReference<MockResponse> next = new AtomicReference<>();
    JdbcClient jdbc;
    AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T10:00:00Z"));
    Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now.get(); }
    };

    @BeforeEach
    void setUp(@TempDir Path dir) throws Exception {
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest r) {
                calls.incrementAndGet();
                if (!"key".equals(r.getRequestUrl().queryParameter("apikey"))) {
                    return new MockResponse().setResponseCode(401).setBody("{\"error\":\"Invalid API key\"}");
                }
                if (next.get() != null) {
                    return next.get();
                }
                return switch (r.getRequestUrl().encodedPath()) {
                    case "/tmdb/movie/603" -> new MockResponse().setBody(MATRIX);
                    case "/tmdb/show/1399" -> new MockResponse().setBody("""
                            {"ratings": [{"source": "tomatoes", "value": 89, "votes": 500},
                                         {"source": "popcorn", "value": null, "votes": 0}]}""");
                    case "/tmdb/movie/7" -> new MockResponse().setBody("""
                            {"ratings": [{"source": "tomatoes", "value": 0, "score": 0, "votes": 0}]}""");
                    default -> new MockResponse().setResponseCode(404).setBody("{\"error\":\"Not found\"}");
                };
            }
        });
        server.start();
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dir.resolve("t.db"));
        jdbc = JdbcClient.create(ds);
        jdbc.sql(Files.readString(Path.of("src/main/resources/db/migration/V10__title_ratings.sql"))).update();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    MdbListClient client(String key) {
        return new MdbListClient(new OkHttpClient(), new ObjectMapper(), server.url("/"), key);
    }

    RatingService service(int limit) {
        return new RatingService(client("key"), new RatingStore(jdbc), true, limit, clock, Runnable::run, 0);
    }

    @Test
    void readsTheCriticsAndAudienceScores() throws Exception {
        assertEquals(new TitleRating(83, 85), client("key").fetch(ContentType.MOVIE, 603));
        assertEquals(new TitleRating(89, null), client("key").fetch(ContentType.TV, 1399));
        assertEquals(TitleRating.NONE, client("key").fetch(ContentType.MOVIE, 7), "0 with no votes is no score");
        assertEquals(TitleRating.NONE, client("key").fetch(ContentType.MOVIE, 99), "unknown to MDBList");
        assertTrue(server.takeRequest().getRequestUrl().encodedPath().equals("/tmdb/movie/603"));
        assertTrue(server.takeRequest().getRequestUrl().encodedPath().equals("/tmdb/show/1399"));
    }

    @Test
    void aBadKeyIsRefused() {
        MdbListClient.Refused e = assertThrows(MdbListClient.Refused.class, () -> client("nope").fetch(ContentType.MOVIE, 603));
        assertEquals(401, e.status);
    }

    @Test
    void looksUpNewTitlesOnceAndThenAnswersFromTheCache() {
        RatingService s = service(100);
        RatingService.View first = s.lookup(List.of("MOVIE:603", "TV:1399", "MOVIE:99", "junk", "MOVIE:603"));
        assertEquals(List.of("MOVIE:603", "TV:1399", "MOVIE:99"), first.pending());
        assertEquals(3, calls.get());

        RatingService.View second = s.lookup(List.of("MOVIE:603", "TV:1399", "MOVIE:99"));
        assertEquals(Map.of("MOVIE:603", new TitleRating(83, 85), "TV:1399", new TitleRating(89, null)), second.ratings());
        assertTrue(second.pending().isEmpty());
        assertEquals(3, calls.get(), "kept answers, including 'no score', are not asked again");
    }

    @Test
    void asksAgainWhenAnAnswerIsOld() {
        RatingService s = service(100);
        s.lookup(List.of("MOVIE:603", "MOVIE:99"));
        now.set(now.get().plus(java.time.Duration.ofDays(8)));
        s.lookup(List.of("MOVIE:603", "MOVIE:99"));
        assertEquals(3, calls.get(), "'no score' is asked again after a week");
        now.set(now.get().plus(java.time.Duration.ofDays(30)));
        RatingService.View v = s.lookup(List.of("MOVIE:603"));
        assertEquals(4, calls.get(), "a score is asked again after a month");
        assertEquals(new TitleRating(83, 85), v.ratings().get("MOVIE:603"), "the old score shows meanwhile");
        assertTrue(v.pending().isEmpty());
    }

    @Test
    void staysWithinTheDailyBudget() {
        RatingService s = service(2);
        s.lookup(List.of("MOVIE:1", "MOVIE:2", "MOVIE:3"));
        assertEquals(2, calls.get());
        RatingService.View v = s.lookup(List.of("MOVIE:3"));
        assertTrue(v.pending().isEmpty(), "nothing is pending once today's budget is used");
        assertEquals(2, calls.get());
        now.set(now.get().plus(java.time.Duration.ofDays(1)));
        s.lookup(List.of("MOVIE:3"));
        assertEquals(3, calls.get(), "a new day, a new budget");
    }

    @Test
    void stopsForTheDayWhenMdbListSaysSo() {
        RatingService s = service(100);
        next.set(new MockResponse().setResponseCode(429).setBody("{\"error\":\"limit\"}"));
        s.lookup(List.of("MOVIE:1", "MOVIE:2", "MOVIE:3"));
        assertEquals(1, calls.get(), "the rest of the queue is dropped");
        next.set(null);
        assertTrue(s.lookup(List.of("MOVIE:603")).pending().isEmpty());
        assertEquals(1, calls.get());
        now.set(now.get().plus(java.time.Duration.ofDays(1)));
        s.lookup(List.of("MOVIE:603"));
        assertEquals(2, calls.get());
    }

    @Test
    void doesNothingWithoutAKey() {
        RatingService s = new RatingService(client(""), new RatingStore(jdbc), false, 100, clock, Runnable::run, 0);
        RatingService.View v = s.lookup(List.of("MOVIE:603"));
        assertFalse(v.available());
        assertEquals(0, calls.get());
        assertNull(v.ratings().get("MOVIE:603"));
    }
}
