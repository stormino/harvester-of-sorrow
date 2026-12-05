package com.github.stormino.service.suggest;

import com.github.stormino.model.DownloadTask.ContentType;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TmdbCatalogTest {

    MockWebServer server;
    TmdbCatalog tmdb;
    final AtomicInteger calls = new AtomicInteger();

    static final String MOVIE = """
            {"id": 603, "title": "The Matrix", "original_title": "The Matrix", "release_date": "1999-03-31",
             "overview": "A hacker.", "poster_path": "/m.jpg", "backdrop_path": "/b.jpg", "popularity": 80.5, "vote_average": 8.2, "vote_count": 25000,
             "original_language": "en", "genres": [{"id": 28, "name": "Action"}, {"id": 878, "name": "Science Fiction"}],
             "production_countries": [{"iso_3166_1": "US"}],
             "belongs_to_collection": {"id": 2344, "name": "The Matrix Collection"},
             "keywords": {"keywords": [{"id": 310, "name": "artificial intelligence"}, {"id": 4565, "name": "dystopia"}]},
             "credits": {"cast": [{"id": 6384, "name": "Keanu Reeves", "order": 0}],
                         "crew": [{"id": 9340, "name": "Lana Wachowski", "job": "Director"},
                                  {"id": 1, "name": "Someone", "job": "Grip"}]},
             "recommendations": {"results": [{"id": 604, "title": "The Matrix Reloaded", "release_date": "2003-05-15",
                                   "poster_path": "/r.jpg", "genre_ids": [28], "vote_average": 7, "vote_count": 9000}]},
             "similar": {"results": [{"id": 1, "title": "Adult", "adult": true}]}}""";

    static final String SHOW = """
            {"id": 95480, "name": "Slow Horses", "first_air_date": "2022-04-01", "origin_country": ["GB"],
             "original_language": "en", "genres": [{"id": 80, "name": "Crime"}, {"id": 18, "name": "Drama"}],
             "created_by": [{"id": 11, "name": "Will Smith"}],
             "keywords": {"results": [{"id": 470, "name": "spy"}]},
             "aggregate_credits": {"cast": [{"id": 2, "name": "Gary Oldman"}], "crew": []},
             "recommendations": {"results": []}, "similar": {"results": []}}""";

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest r) {
                calls.incrementAndGet();
                String path = r.getRequestUrl().encodedPath();
                if (!"k".equals(r.getRequestUrl().queryParameter("api_key"))) {
                    return new MockResponse().setResponseCode(401);
                }
                return switch (path) {
                    case "/3/movie/603" -> new MockResponse().setBody(MOVIE);
                    case "/3/tv/95480" -> new MockResponse().setBody(SHOW);
                    case "/3/person/9340/combined_credits" -> new MockResponse().setBody("""
                            {"cast": [{"id": 5, "title": "Cameo", "media_type": "movie", "order": 30}],
                             "crew": [{"id": 6, "title": "Cloud Atlas", "media_type": "movie", "job": "Director"},
                                      {"id": 7, "name": "Sense8", "media_type": "tv", "job": "Creator"},
                                      {"id": 8, "title": "Catering", "media_type": "movie", "job": "Caterer"}]}""");
                    case "/3/discover/tv" -> new MockResponse().setBody("""
                            {"results": [{"id": 9, "name": "Dark", "first_air_date": "2017-12-01", "original_language": "de",
                              "origin_country": ["DE"], "genre_ids": [80], "popularity": 12, "vote_average": 8.4, "vote_count": 6000}]}""");
                    default -> new MockResponse().setResponseCode(404);
                };
            }
        });
        server.start();
        tmdb = new TmdbCatalog(new OkHttpClient(), new ObjectMapper(), server.url("/3/").toString(), "k");
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    void readsAFilmWithEverythingAppended() throws Exception {
        TitleDetails d = tmdb.details(ContentType.MOVIE, 603).orElseThrow();
        assertEquals("The Matrix", d.title().title());
        assertEquals(1999, d.title().year());
        assertEquals(List.of(28, 878), d.title().genreIds());
        assertEquals(List.of("US"), d.title().countries());
        assertEquals("https://image.tmdb.org/t/p/w342/m.jpg", d.title().posterUrl());
        assertEquals("https://image.tmdb.org/t/p/w1280/b.jpg", d.title().backdropUrl());
        assertEquals(List.of("artificial intelligence", "dystopia"), d.keywords().stream().map(TitleDetails.Feature::name).toList());
        assertEquals(List.of("Lana Wachowski:director", "Keanu Reeves:cast"),
                d.people().stream().map(p -> p.name() + ":" + p.role()).toList());
        assertEquals("The Matrix Collection", d.collection().name());
        assertEquals(List.of(604), d.recommendations().stream().map(Candidate::tmdbId).toList());
        assertTrue(d.similar().isEmpty(), "adult titles are dropped");
        RecordedRequest req = server.takeRequest();
        assertEquals("keywords,credits,recommendations,similar", req.getRequestUrl().queryParameter("append_to_response"));
    }

    @Test
    void readsAShowWithItsCreatorsAndKeywords() {
        TitleDetails d = tmdb.details(ContentType.TV, 95480).orElseThrow();
        assertEquals(List.of("GB"), d.title().countries());
        assertEquals(List.of("spy"), d.keywords().stream().map(TitleDetails.Feature::name).toList());
        assertEquals("Will Smith:creator", d.people().get(0).name() + ":" + d.people().get(0).role());
        assertNull(d.collection());
    }

    @Test
    void cachesAnswers() {
        tmdb.details(ContentType.MOVIE, 603);
        tmdb.details(ContentType.MOVIE, 603);
        assertEquals(1, calls.get());
    }

    @Test
    void aMakersWorkIsWhatTheyMade() {
        List<Candidate> work = tmdb.work(new TitleDetails.Person(9340, "Lana Wachowski", "director"));
        assertEquals(List.of("Cloud Atlas", "Sense8"), work.stream().map(Candidate::title).toList());
        assertEquals(ContentType.TV, work.get(1).type());
    }

    @Test
    void discoverPassesTheFilters() throws Exception {
        List<Candidate> dark = tmdb.discover(ContentType.TV, Map.of("with_original_language", "de"));
        assertEquals("Dark", dark.get(0).title());
        assertEquals("de", server.takeRequest().getRequestUrl().queryParameter("with_original_language"));
    }

    @Test
    void failuresAreEmpty() {
        assertTrue(tmdb.details(ContentType.MOVIE, 1).isEmpty());
        assertTrue(new TmdbCatalog(new OkHttpClient(), new ObjectMapper(), server.url("/3/").toString(), "")
                .details(ContentType.MOVIE, 603).isEmpty());
    }

    @Test
    void aboutAFilmHasPlotFactsAndPeople() {
        var a = TmdbCatalog.parseAbout(false, new ObjectMapper().readTree("""
                {"title": "The Matrix", "original_title": "The Matrix", "tagline": "Welcome to the Real World.",
                 "overview": "A hacker learns the truth.", "runtime": 136, "release_date": "1999-03-31", "status": "Released",
                 "original_language": "en", "spoken_languages": [{"iso_639_1": "en", "english_name": "English"}],
                 "genres": [{"name": "Action"}, {"name": "Science Fiction"}], "production_countries": [{"name": "United States of America"}],
                 "credits": {"cast": [{"name": "Keanu Reeves", "character": "Neo", "profile_path": "/k.jpg"},
                                      {"name": "Carrie-Anne Moss", "character": ""}],
                             "crew": [{"name": "Lana Wachowski", "job": "Director"}, {"name": "Lilly Wachowski", "job": "Director"},
                                      {"name": "Lana Wachowski", "job": "Writer"}, {"name": "Someone", "job": "Writer"},
                                      {"name": "Grip Person", "job": "Grip"}]}}"""));
        assertEquals("Welcome to the Real World.", a.tagline());
        assertEquals(136, a.runtime());
        assertEquals("1999-03-31", a.releaseDate());
        assertEquals(List.of("Action", "Science Fiction"), a.genres());
        assertEquals(List.of("Lana Wachowski", "Lilly Wachowski"), a.directors());
        assertEquals(List.of("Someone"), a.writers()); // the directors are not listed again
        assertEquals("English", a.originalLanguage());
        assertEquals("Neo", a.cast().get(0).character());
        assertEquals("https://image.tmdb.org/t/p/w185/k.jpg", a.cast().get(0).photoUrl());
        assertNull(a.cast().get(1).character());
        assertNull(a.seasons());
    }

    @Test
    void aboutAShowHasCreatorsSeasonsAndEpisodeCounts() {
        var a = TmdbCatalog.parseAbout(true, new ObjectMapper().readTree("""
                {"name": "Slow Horses", "first_air_date": "2022-04-01", "last_air_date": "2025-10-01", "status": "Returning Series",
                 "episode_run_time": [], "number_of_seasons": 5, "number_of_episodes": 30, "origin_country": ["GB"],
                 "networks": [{"name": "Apple TV+"}], "created_by": [{"name": "Will Smith"}],
                 "aggregate_credits": {"cast": [{"name": "Gary Oldman", "roles": [{"character": "Jackson Lamb"}], "total_episode_count": 30}],
                                       "crew": [{"name": "Mick Herron", "jobs": [{"job": "Novel"}]}]}}"""));
        assertEquals(List.of("Will Smith"), a.directors());
        assertEquals(List.of("Mick Herron"), a.writers());
        assertEquals(5, a.seasons());
        assertEquals(30, a.episodes());
        assertEquals(List.of("Apple TV+"), a.networks());
        assertEquals(List.of("GB"), a.countries());
        assertNull(a.runtime());
        assertEquals("Jackson Lamb", a.cast().get(0).character());
        assertEquals(30, a.cast().get(0).episodes());
    }
}
