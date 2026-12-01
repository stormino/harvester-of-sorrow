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
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RatingServiceTest {

    static final String MATRIX = """
            {"title": "The Matrix", "ids": {"imdb": "tt0133093", "tmdb": 603}, "score": 82, "age_rating": 15,
             "awards": "Won 4 Oscars.", "ratings": [
              {"source": "imdb", "value": 8.7, "score": 87, "votes": 2100000},
              {"source": "tomatoes", "value": 83, "score": 83, "votes": 160},
              {"source": "popcorn", "value": 85, "score": 85, "votes": 250000},
              {"source": "metacritic", "value": 73, "score": 73, "votes": 35},
              {"source": "letterboxd", "value": 4.2, "score": 84, "votes": 3000000},
              {"source": "rogerebert", "value": 3.0, "score": null, "votes": null}
            ]}""";
    static final TitleRating MATRIX_RATING = new TitleRating(83, 85, 87, 2100000, 73, 84, 82, 15, "Won 4 Oscars.");

    MockWebServer server;
    final ObjectMapper json = new ObjectMapper();
    /** The ids of each request, "movie:[603, 99]". */
    final List<String> calls = new CopyOnWriteArrayList<>();
    final AtomicReference<MockResponse> next = new AtomicReference<>();
    /** What the fake MDBList knows, by "movie:603". */
    final Map<String, String> known = new HashMap<>(Map.of(
            "movie:603", MATRIX,
            "show:1399", """
                    {"ids": {"tmdb": 1399}, "ratings": [{"source": "tomatoes", "value": 89, "votes": 500},
                                 {"source": "popcorn", "value": null, "votes": 0}]}""",
            "movie:7", """
                    {"ids": {"tmdb": 7}, "score": 0, "ratings": [{"source": "tomatoes", "value": 0, "score": 0, "votes": 0}]}"""));
    JdbcClient jdbc;
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T10:00:00Z"));
    final Clock clock = new Clock() {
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
                String type = r.getRequestUrl().encodedPath().replace("/tmdb/", "");
                List<Integer> ids = new ArrayList<>();
                json.readTree(r.getBody().readUtf8()).path("ids").forEach(n -> ids.add(n.asInt()));
                calls.add(r.getMethod() + " " + type + ":" + ids);
                if (!"key".equals(r.getRequestUrl().queryParameter("apikey"))) {
                    return new MockResponse().setResponseCode(401).setBody("{\"error\":\"Invalid API key\"}");
                }
                if (next.get() != null) {
                    return next.get();
                }
                String found = String.join(",", ids.stream().map(id -> known.get(type + ":" + id))
                        .filter(java.util.Objects::nonNull).toList());
                return new MockResponse().setBody("[" + found + "]").setHeader("x-ratelimit-remaining", "500");
            }
        });
        server.start();
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dir.resolve("t.db"));
        jdbc = JdbcClient.create(ds);
        for (String v : List.of("V10__title_ratings.sql", "V11__title_rating_scores.sql")) {
            for (String stmt : Files.readString(Path.of("src/main/resources/db/migration", v)).split(";")) {
                if (!stmt.replaceAll("(?m)--.*$", "").isBlank()) {
                    jdbc.sql(stmt).update();
                }
            }
        }
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    MdbListClient client(String key) {
        return new MdbListClient(new OkHttpClient(), json, server.url("/"), key);
    }

    RatingService service(int limit) {
        return new RatingService(client("key"), new RatingStore(jdbc), true, limit, clock, Runnable::run, 0);
    }

    static List<String> movies(int from, int count) {
        return IntStream.range(from, from + count).mapToObj(i -> "MOVIE:" + i).toList();
    }

    @Test
    void readsEveryScoreOfManyTitlesInOneRequest() throws Exception {
        MdbListClient.Batch b = client("key").fetch(ContentType.MOVIE, List.of(603, 7, 99));
        assertEquals(Map.of(603, MATRIX_RATING, 7, TitleRating.NONE), b.found(), "0 with no votes is no score; 99 is unknown");
        assertEquals(500, b.remaining());
        assertEquals(new TitleRating(89, null), client("key").fetch(ContentType.TV, List.of(1399)).found().get(1399));
        assertEquals(List.of("POST movie:[603, 7, 99]", "POST show:[1399]"), calls);
    }

    @Test
    void aBadKeyIsRefused() {
        MdbListClient.Refused e = assertThrows(MdbListClient.Refused.class, () -> client("nope").fetch(ContentType.MOVIE, List.of(603)));
        assertEquals(401, e.status);
    }

    @Test
    void looksUpNewTitlesOnceAndThenAnswersFromTheCache() {
        RatingService s = service(100);
        RatingService.View first = s.lookup(List.of("MOVIE:603", "TV:1399", "MOVIE:99", "junk", "MOVIE:603"));
        assertEquals(List.of("MOVIE:603", "TV:1399", "MOVIE:99"), first.pending());
        assertEquals(List.of("POST movie:[603, 99]", "POST show:[1399]"), calls, "one request per type");

        RatingService.View second = s.lookup(List.of("MOVIE:603", "TV:1399", "MOVIE:99"));
        assertEquals(Map.of("MOVIE:603", MATRIX_RATING, "TV:1399", new TitleRating(89, null)), second.ratings());
        assertTrue(second.pending().isEmpty());
        assertEquals(2, calls.size(), "kept answers, including 'no score', are not asked again");
    }

    @Test
    void asksAtMost200TitlesOfOneTypePerRequest() {
        List<Runnable> later = new ArrayList<>();
        RatingService s = new RatingService(client("key"), new RatingStore(jdbc), true, 100, clock, later::add, 0);
        s.lookup(movies(1, 150));
        List<String> mixed = new ArrayList<>(List.of("TV:1", "TV:2"));
        mixed.addAll(movies(1000, 150));
        s.lookup(mixed);
        assertEquals(1, later.size(), "one worker");
        later.getFirst().run();
        assertEquals(3, calls.size(), "200 movies, then the 2 shows, then the other 100 movies: " + calls);
        assertTrue(calls.getFirst().startsWith("POST movie:[1, 2, "));
        assertEquals("POST show:[1, 2]", calls.get(1));
    }

    @Test
    void asksAgainWhenAnAnswerIsOld() {
        RatingService s = service(100);
        s.lookup(List.of("MOVIE:603", "MOVIE:99"));
        now.set(now.get().plus(Duration.ofDays(8)));
        s.lookup(List.of("MOVIE:603", "MOVIE:99"));
        assertEquals("POST movie:[99]", calls.getLast(), "'no score' is asked again after a week");
        now.set(now.get().plus(Duration.ofDays(30)));
        RatingService.View v = s.lookup(List.of("MOVIE:603"));
        assertEquals(3, calls.size(), "a score is asked again after a month");
        assertEquals(MATRIX_RATING, v.ratings().get("MOVIE:603"), "the old score shows meanwhile");
        assertTrue(v.pending().isEmpty());
    }

    @Test
    void keepsAScoreMdbListLostForAWhile() {
        RatingService s = service(100);
        s.lookup(List.of("MOVIE:603"));
        known.put("movie:603", MATRIX.replace("\"value\": 83, \"score\": 83", "\"value\": null, \"score\": null")
                .replace("\"value\": 8.7, \"score\": 87", "\"value\": 8.8, \"score\": 88"));
        now.set(now.get().plus(Duration.ofDays(31)));
        s.lookup(List.of("MOVIE:603"));
        TitleRating r = s.lookup(List.of("MOVIE:603")).ratings().get("MOVIE:603");
        assertEquals(83, r.tomatometer(), "kept");
        assertEquals(88, r.imdb(), "updated");
    }

    @Test
    void oldRowsFromBeforeTheMigrationAreAskedAgain() {
        jdbc.sql("INSERT INTO title_rating (content_type, tmdb_id, tomatometer, audience, fetched_at) VALUES ('MOVIE', 603, 80, 80, '2000-01-01T00:00')").update();
        RatingService.View v = service(100).lookup(List.of("MOVIE:603"));
        assertEquals(new TitleRating(80, 80), v.ratings().get("MOVIE:603"));
        assertTrue(v.pending().isEmpty());
        assertEquals(1, calls.size());
    }

    @Test
    void staysWithinTheDailyBudgetOfRequests() {
        RatingService s = service(2);
        s.lookup(List.of("MOVIE:1", "TV:2", "MOVIE:3"));
        s.lookup(List.of("TV:4"));
        assertEquals(2, calls.size());
        RatingService.View v = s.lookup(List.of("TV:5"));
        assertTrue(v.pending().isEmpty(), "nothing is pending once today's budget is used");
        assertEquals(2, calls.size());
        now.set(now.get().plus(Duration.ofDays(1)));
        s.lookup(List.of("TV:5"));
        assertEquals(3, calls.size(), "a new day, a new budget");
    }

    @Test
    void believesMdbListAboutWhatIsLeftToday() {
        RatingService s = service(900);
        next.set(new MockResponse().setBody("[]").setHeader("x-ratelimit-remaining", "0"));
        s.lookup(List.of("MOVIE:1"));
        next.set(null);
        assertTrue(s.lookup(List.of("MOVIE:2")).pending().isEmpty());
        assertEquals(1, calls.size(), "used elsewhere with the same key");
    }

    @Test
    void stopsForTheDayWhenMdbListSaysSo() {
        RatingService s = service(100);
        next.set(new MockResponse().setResponseCode(429).setBody("{\"error\":\"limit\"}"));
        s.lookup(List.of("MOVIE:1", "TV:2"));
        assertEquals(1, calls.size(), "the rest of the queue is dropped");
        next.set(null);
        assertTrue(s.lookup(List.of("MOVIE:603")).pending().isEmpty());
        assertEquals(1, calls.size());
        now.set(now.get().plus(Duration.ofDays(1)));
        s.lookup(List.of("MOVIE:603"));
        assertEquals(2, calls.size());
    }

    @Test
    void theSuggestionsRunWaitsForTheScores() {
        RatingService s = new RatingService(client("key"), new RatingStore(jdbc), true, 2, clock, r -> { }, 0);
        assertEquals(Map.of("MOVIE:603", MATRIX_RATING), s.scoresNow(List.of("MOVIE:603", "MOVIE:99", "TV:1399")).entrySet()
                .stream().filter(e -> e.getKey().startsWith("MOVIE")).collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue)));
        assertEquals(2, calls.size(), "one request per type, at once");
        s.scoresNow(List.of("MOVIE:603", "MOVIE:99"));
        assertEquals(2, calls.size(), "kept");
        assertTrue(s.scoresNow(List.of("MOVIE:5")).isEmpty(), "budget used: what is kept, nothing more");
        assertEquals(2, calls.size());
    }

    @Test
    void doesNothingWithoutAKey() {
        RatingService s = new RatingService(client(""), new RatingStore(jdbc), false, 100, clock, Runnable::run, 0);
        RatingService.View v = s.lookup(List.of("MOVIE:603"));
        assertFalse(v.available());
        assertEquals(0, calls.size());
        assertNull(v.ratings().get("MOVIE:603"));
    }
}
