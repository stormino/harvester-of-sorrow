package com.github.stormino.service.lists;

import com.github.stormino.api.ApiException;
import com.github.stormino.api.dto.WatchlistRequest;
import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.service.suggest.Suggestions;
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
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListServiceTest {

    final java.util.List<Object> notices = new java.util.concurrent.CopyOnWriteArrayList<>();

    MockWebServer server;
    final ObjectMapper json = new ObjectMapper();
    final List<String> calls = new CopyOnWriteArrayList<>();
    /** Ids of the shows on list 2194, newest first. */
    final AtomicReference<List<Integer>> shows = new AtomicReference<>(List.of(1, 2, 3));
    final Set<String> hidden = new HashSet<>();
    final Set<String> watchlist = new HashSet<>();
    final List<WatchlistRequest> added = new ArrayList<>();
    final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T10:00:00Z"));
    final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return now.get(); }
    };
    JdbcClient jdbc;

    static final String LIST = """
            {"id": 2194, "user_name": "garycrawfordgc", "name": "Latest TV Shows", "mediatype": "show", "items": 300,
             "likes": 4029, "description": ""}""";

    String show(int id) {
        return """
                {"id": %d, "mediatype": "show", "ids": {"tmdb": %d}, "title": "Show %d", "release_year": 2026,
                 "release_date": "2026-11-24", "language": "%s", "poster": "https://image.tmdb.org/t/p/w200/p%d.jpg",
                 "description": "About %d", "genres": ["science-fiction", "drama"],
                 "ratings": [{"source": "tmdb", "value": 60, "score": 60, "votes": 101},
                             {"source": "mdblist", "value": null, "score": 64, "votes": null}]}"""
                .formatted(id, id, id, id == 2 ? "it" : "en", id, id);
    }

    @BeforeEach
    void setUp(@TempDir Path dir) throws Exception {
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest r) {
                String path = r.getRequestUrl().encodedPath();
                calls.add(path + (r.getRequestUrl().queryParameter("sort") != null ? "?sort=" + r.getRequestUrl().queryParameter("sort") : ""));
                return switch (path) {
                    case "/lists/user" -> new MockResponse().setBody("[{\"id\": 77, \"name\": \"Mine\", \"items\": 3}]");
                    case "/lists/top" -> new MockResponse().setBody("[" + LIST + ", {\"id\": 77, \"name\": \"Mine\"}]");
                    case "/lists/search" -> new MockResponse().setBody("[" + LIST + "]");
                    case "/lists/2194" -> new MockResponse().setBody("[" + LIST + "]");
                    case "/lists/2194/items" -> new MockResponse().setBody("{\"movies\": [], \"shows\": ["
                            + shows.get().stream().map(ListServiceTest.this::show).collect(Collectors.joining(",")) + "]}");
                    default -> new MockResponse().setResponseCode(404).setBody("{\"error\": \"not found\"}");
                };
            }
        });
        server.start();
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dir.resolve("t.db"));
        jdbc = JdbcClient.create(ds);
        jdbc.sql(Files.readString(Path.of("src/main/resources/db/migration/V12__followed_lists.sql"))).update();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    ListService service(boolean available) {
        return new ListService(new MdbListLists(new OkHttpClient(), json, server.url("/"), "key"), new ListStore(jdbc, json),
                available, u -> hidden, u -> watchlist, (u, req) -> added.add(req), (t, id) -> id == 1, clock, notices::add);
    }

    @Test
    void searchWithoutAQueryGivesYourListsThenTheMostLiked() {
        List<ListInfo> found = service(true).search("");
        assertEquals(List.of(77, 2194), found.stream().map(ListInfo::id).toList(), "own lists first, once");
        assertEquals(new ListInfo(2194, "Latest TV Shows", "garycrawfordgc", "show", 300, 4029, null), found.get(1));
        assertEquals(List.of(2194), service(true).search("latest").stream().map(ListInfo::id).toList());
    }

    @Test
    void aFollowedListIsARow() {
        ListService s = service(true);
        s.follow("ann", 2194, false);
        hidden.add("TV:3");
        List<Suggestions.Row> rows = s.rows("ann");
        assertEquals(1, rows.size());
        Suggestions.Row row = rows.getFirst();
        assertEquals("LIST", row.kind());
        assertEquals("Latest TV Shows", row.title());
        assertEquals("MDBList · by garycrawfordgc", row.subtitle());
        assertEquals(List.of("TV:1", "TV:2"), row.items().stream().map(Suggestions.Item::titleKey).toList(), "turned down: left out");
        Suggestions.Item first = row.items().getFirst();
        assertEquals("https://image.tmdb.org/t/p/w342/p1.jpg", first.posterUrl());
        assertEquals(6.0, first.rating());
        assertEquals("Science fiction · MDBList score 64", first.reason());
        assertTrue(first.onVixSrc());
        assertEquals(List.of("Science fiction", "Italian"), row.items().get(1).tags());
        assertTrue(s.rows("bob").isEmpty(), "per user");

        int before = calls.size();
        s.rows("ann");
        assertEquals(before, calls.size(), "kept for a while");
        now.set(now.get().plus(Duration.ofHours(7)));
        s.rows("ann");
        assertEquals(before + 1, calls.size());
    }

    @Test
    void newTitlesOnAnAutoListJoinTheWatchlistOnce() {
        ListService s = service(true);
        s.follow("ann", 2194, true);
        assertEquals(0, s.check("ann"), "what was on the list when followed is not new");

        shows.set(List.of(5, 4, 1, 2, 3));
        watchlist.add("TV:4");
        assertEquals(1, s.check("ann"), "TV:4 is already on the watchlist");
        WatchlistRequest r = added.getFirst();
        assertEquals("TV:5", r.titleKey());
        assertEquals(ContentType.TV, r.contentType());
        assertEquals("Show 5", r.title());
        assertEquals(Boolean.FALSE, r.available(), "waiting until the daily check finds a source");
        assertEquals("https://www.themoviedb.org/tv/5", r.externalUrl());
        assertEquals(0, s.check("ann"), "once");
        com.github.stormino.service.notify.Notice n = (com.github.stormino.service.notify.Notice) notices.getFirst();
        assertEquals("ann", n.user());
        assertEquals("Show 5 added to your watchlist", n.title());
        assertEquals("New on Latest TV Shows: Show 5", n.body());
        assertTrue(calls.stream().filter(c -> c.endsWith("/items?sort=added")).count() >= 3, "newest first");
    }

    @Test
    void atMostTenADayFromOneList() {
        ListService s = service(true);
        s.follow("ann", 2194, true);
        shows.set(IntStream.range(100, 130).boxed().toList());
        assertEquals(ListService.MAX_NEW_PER_DAY, s.check("ann"));
        assertEquals(0, s.check("ann"), "the rest are seen");
    }

    @Test
    void turningAutoOnLaterOnlyAddsWhatComesNext() {
        ListService s = service(true);
        s.follow("ann", 2194, false);
        shows.set(List.of(4, 1, 2, 3));
        assertEquals(0, s.check("ann"), "not an auto list");
        assertTrue(s.setAutoWatchlist("ann", 2194, true).lists().getFirst().autoWatchlist());
        assertEquals(0, s.check("ann"));
        shows.set(List.of(6, 4, 1, 2, 3));
        assertEquals(1, s.check("ann"));
    }

    @Test
    void unfollowAndLimits() {
        ListService s = service(true);
        s.follow("ann", 2194, false);
        assertEquals(1, s.view("ann").lists().size());
        assertTrue(s.unfollow("ann", 2194).lists().isEmpty());
        ApiException e = assertThrows(ApiException.class, () -> s.follow("ann", 999, false));
        assertEquals(404, e.getStatus().value());
        assertThrows(ApiException.class, () -> s.setAutoWatchlist("ann", 2194, true));
    }

    @Test
    void nothingWithoutAKey() {
        ListService s = service(false);
        assertFalse(s.view("ann").available());
        assertTrue(s.rows("ann").isEmpty());
        assertThrows(ApiException.class, () -> s.search(""));
        s.checkAll();
        assertTrue(calls.isEmpty());
    }

    @Test
    void readsListEntries() throws Exception {
        ListEntry e = MdbListLists.entry(json.readTree(show(2))).orElseThrow();
        assertEquals(new ListEntry(ContentType.TV, 2, "Show 2", 2026, "2026-11-24", "https://image.tmdb.org/t/p/w342/p2.jpg",
                "About 2", List.of("science-fiction", "drama"), "it", 6.0, 101, 64), e);
        assertTrue(MdbListLists.entry(json.readTree("{\"mediatype\": \"episode\", \"ids\": {\"tmdb\": 5}, \"title\": \"x\"}")).isEmpty());
        assertNull(ListService.request(MdbListLists.entry(json.readTree(show(2).replace("2026-11-24", "2026"))).orElseThrow()).releaseDate());
    }
}
