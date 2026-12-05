package com.github.stormino.service.calendar;

import com.github.stormino.api.dto.WatchlistItemDto;
import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.model.MediaSource;
import com.github.stormino.model.MonitoredShow;
import com.github.stormino.service.suggest.TmdbCatalog;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CalendarServiceTest {

    static final ZoneId ROME = ZoneId.of("Europe/Rome");
    static final LocalDate TODAY = LocalDate.parse("2026-12-02");
    final Clock clock = Clock.fixed(Instant.parse("2026-12-02T09:00:00Z"), ROME);

    MockWebServer tmdbServer;
    MockWebServer tvmazeServer;
    final List<String> tvmazeCalls = new CopyOnWriteArrayList<>();
    final AtomicInteger throttle = new AtomicInteger();
    final List<MonitoredShow> monitored = new ArrayList<>();
    final List<WatchlistItemDto> watchlist = new ArrayList<>();
    @TempDir
    Path library;

    static String d(int days) {
        return TODAY.plusDays(days).toString();
    }

    @BeforeEach
    void setUp() throws Exception {
        tmdbServer = new MockWebServer();
        tmdbServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest r) {
                return switch (r.getRequestUrl().encodedPath()) {
                    case "/3/tv/1399" -> new MockResponse().setBody("""
                            {"name": "Silo", "poster_path": "/silo.jpg", "external_ids": {"imdb_id": "tt14688458", "tvdb_id": 1}}""");
                    case "/3/tv/2" -> new MockResponse().setBody("""
                            {"name": "Small Show", "external_ids": {"imdb_id": null, "tvdb_id": null},
                             "last_episode_to_air": {"season_number": 1, "episode_number": 3, "air_date": "%s"},
                             "next_episode_to_air": {"season_number": 1, "episode_number": 4, "name": "Four", "air_date": "%s"}}"""
                            .formatted(d(-30), d(3)));
                    case "/3/movie/603" -> new MockResponse().setBody("""
                            {"title": "The Movie", "release_date": "%s", "release_dates": {"results": [
                              {"iso_3166_1": "US", "release_dates": [{"type": 4, "release_date": "%sT00:00:00.000Z"}]},
                              {"iso_3166_1": "IT", "release_dates": [{"type": 3, "release_date": "%sT00:00:00.000Z"},
                                                                     {"type": 4, "release_date": "%sT00:00:00.000Z"}]}]}}"""
                            .formatted(d(-20), d(10), d(-3), d(20)));
                    default -> new MockResponse().setResponseCode(404);
                };
            }
        });
        tmdbServer.start();
        tvmazeServer = new MockWebServer();
        tvmazeServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest r) {
                tvmazeCalls.add(r.getPath());
                if (throttle.getAndDecrement() > 0) {
                    return new MockResponse().setResponseCode(429);
                }
                String path = r.getRequestUrl().encodedPath();
                if (path.equals("/lookup/shows")) {
                    return "tt14688458".equals(r.getRequestUrl().queryParameter("imdb"))
                            ? new MockResponse().setBody("{\"id\": 82}") : new MockResponse().setResponseCode(404);
                }
                if (path.equals("/shows/82/episodes")) {
                    return new MockResponse().setBody("""
                            [{"season": 2, "number": 1, "name": "Old", "airdate": "%s", "airstamp": "%sT02:00:00+00:00", "type": "regular"},
                             {"season": 2, "number": 5, "name": "Episode 5", "airdate": "%s", "airstamp": "%sT02:00:00+00:00", "type": "regular"},
                             {"season": 2, "number": 6, "name": "Six", "airdate": "%s", "airstamp": "%sT01:00:00+00:00", "type": "regular"},
                             {"season": 2, "number": 0, "name": "Special", "airdate": "%s", "type": "significant_special"},
                             {"season": 2, "number": 10, "name": "Ten", "airdate": "%s", "airstamp": "", "type": "regular"},
                             {"season": 3, "number": 1, "name": "Far", "airdate": "%s", "type": "regular"}]"""
                            .formatted(d(-10), d(-10), d(-2), d(-2), d(5), d(5), d(6), d(40), d(200)));
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        tvmazeServer.start();
        Files.createDirectories(library.resolve("Silo/Season 02"));
        Files.createFile(library.resolve("Silo/Season 02/Silo.S02E05.mkv"));
        monitored.add(MonitoredShow.builder().id("m").title("Silo").tmdbId(1399).source(MediaSource.VIXSRC)
                .directoryName("Silo").enabled(true).build());
        monitored.add(MonitoredShow.builder().id("off").title("Paused").tmdbId(77).source(MediaSource.VIXSRC)
                .directoryName("Paused").enabled(false).build());
        watchlist.add(item(ContentType.TV, 2, "Small Show"));
        watchlist.add(item(ContentType.TV, 1399, "Silo"));
        watchlist.add(item(ContentType.MOVIE, 603, "The Movie"));
    }

    static WatchlistItemDto item(ContentType type, int id, String title) {
        return new WatchlistItemDto("w" + id, type + ":" + id, type, id, title, null, null, null, null, null, List.of(),
                LocalDateTime.now(), null, List.of(), false, null, null, List.of(), null, false, false);
    }

    @AfterEach
    void tearDown() throws Exception {
        tmdbServer.shutdown();
        tvmazeServer.shutdown();
    }

    CalendarService service() {
        ObjectMapper json = new ObjectMapper();
        return new CalendarService(new TmdbCatalog(new OkHttpClient(), json, tmdbServer.url("/3/").toString(), "k"),
                new TvMazeClient(new OkHttpClient(), json, tvmazeServer.url("/"), 1),
                () -> monitored, u -> watchlist, library.toString(), clock);
    }

    @Test
    void showsEpisodesAndFilmReleasesInOrder() {
        CalendarService.View v = service().calendar("ann");
        assertEquals(TODAY.minusDays(7), v.from());
        List<String> got = v.entries().stream().map(e -> e.date() + " " + e.kind() + " " + e.title()
                + (e.episode() != null ? " S" + e.season() + "E" + e.episode() : "")).toList();
        assertEquals(List.of(
                d(-3) + " CINEMA The Movie",
                d(-2) + " EPISODE Silo S2E5",
                d(3) + " EPISODE Small Show S1E4",
                d(5) + " EPISODE Silo S2E6",
                d(20) + " DIGITAL The Movie",
                d(40) + " EPISODE Silo S2E10"), got, "a week back to 90 days ahead; specials left out; Italian dates first");
    }

    @Test
    void episodeDetails() {
        List<CalendarEntry> e = service().calendar("ann").entries();
        CalendarEntry aired = e.get(1);
        assertTrue(aired.inLibrary());
        assertTrue(aired.monitored() && aired.onWatchlist());
        assertNull(aired.episodeName(), "\"Episode 5\" is no name");
        assertEquals("https://image.tmdb.org/t/p/w342/silo.jpg", aired.posterUrl());
        CalendarEntry next = e.get(3);
        assertEquals(Instant.parse(d(5) + "T01:00:00Z"), next.airsAt());
        assertEquals(TODAY.plusDays(5), next.date(), "02:00 in Rome");
        assertFalse(next.inLibrary());
        assertEquals("Season finale", e.get(5).note());
        CalendarEntry small = e.get(2);
        assertEquals("Four", small.episodeName());
        assertFalse(small.monitored());
        assertNull(small.airsAt(), "TMDB knows only the day");
    }

    @Test
    void tvmazeIsAskedOnceInAWhileAndWaitedForWhenBusy() {
        throttle.set(1);
        CalendarService s = service();
        s.calendar("ann");
        int calls = tvmazeCalls.size();
        s.calendar("ann");
        assertEquals(calls, tvmazeCalls.size(), "kept");
        assertEquals(1, s.calendar("ann").entries().stream().filter(x -> x.title().equals("Silo") && x.episode() == 6).count());
    }

    @Test
    void pausedShowsAndOtherUsersWatchlistsAreLeftOut() {
        watchlist.clear();
        List<CalendarEntry> e = service().calendar("bob").entries();
        assertTrue(e.stream().allMatch(x -> x.title().equals("Silo")), "monitored shows are for everyone");
        assertTrue(e.stream().noneMatch(CalendarEntry::onWatchlist));
    }
}
