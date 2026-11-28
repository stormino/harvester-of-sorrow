package com.github.stormino.service.suggest;

import com.github.stormino.config.AppProperties;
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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JellyfinClientTest {

    MockWebServer server;
    String users = "[{\"Name\": \"Daniele\", \"Id\": \"u1\"}, {\"Name\": \"Anna\", \"Id\": \"u2\"}]";

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest r) {
                if (!String.valueOf(r.getHeader("Authorization")).contains("Token=\"key\"")) {
                    return new MockResponse().setResponseCode(401);
                }
                return switch (r.getRequestUrl().encodedPath()) {
                    case "/Users" -> new MockResponse().setBody(users);
                    case "/Items" -> new MockResponse().setBody("""
                            {"Items": [
                              {"Name": "Slow Horses", "Type": "Series", "ProductionYear": 2022, "RecursiveItemCount": 20,
                               "ProviderIds": {"Tmdb": "95480"},
                               "UserData": {"UnplayedItemCount": 5, "IsFavorite": true, "LastPlayedDate": "2026-11-20T21:00:00.0000000Z"}},
                              {"Name": "The Matrix", "Type": "Movie", "ProviderIds": {"Tmdb": "603"},
                               "UserData": {"Played": true, "PlayCount": 2}},
                              {"Name": "Unwatched", "Type": "Movie", "ProviderIds": {"Tmdb": "12"}, "UserData": {"Played": false}},
                              {"Name": "Home video", "Type": "Movie", "ProviderIds": {}, "UserData": {}}
                            ]}""");
                    default -> new MockResponse().setResponseCode(404);
                };
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    private JellyfinClient client(String map) {
        AppProperties.Jellyfin c = new AppProperties.Jellyfin();
        c.setUrl(server.url("/").toString());
        c.setApiKey("key");
        c.setUsers(map);
        return new JellyfinClient(new OkHttpClient(), new ObjectMapper(), c);
    }

    @Test
    void readsWhatTheUserWatched() throws Exception {
        List<JellyfinClient.Item> items = client("").library("daniele");
        assertEquals(3, items.size(), "titles without a TMDB id are skipped");
        JellyfinClient.Item show = items.get(0);
        assertEquals(ContentType.TV, show.type());
        assertEquals(95480, show.tmdbId());
        assertEquals(0.75, show.watched(), 1e-9);
        assertTrue(show.favourite());
        assertEquals("2026-11-20T21:00:00Z", show.lastPlayed().toString());
        assertEquals(1.0, items.get(1).watched());
        assertEquals(0.0, items.get(2).watched());
        server.takeRequest(); // /Users
        RecordedRequest items1 = server.takeRequest();
        assertEquals("u1", items1.getRequestUrl().queryParameter("userId"));
    }

    @Test
    void mapsUsers() {
        assertEquals(Optional.of("u2"), client("daniele=Anna").userId("daniele"));
        assertEquals(Optional.of("u1"), client("").userId("DANIELE"));
        assertTrue(client("").userId("nobody").isEmpty());
        assertTrue(client("").userId("default").isEmpty(), "two Jellyfin users: no guessing");
        users = "[{\"Name\": \"Daniele\", \"Id\": \"u1\"}]";
        assertEquals(Optional.of("u1"), client("").userId("default"));
    }

    @Test
    void offWithoutUrlOrKey() {
        AppProperties.Jellyfin c = new AppProperties.Jellyfin();
        c.setUrl("http://jellyfin:8096");
        JellyfinClient off = new JellyfinClient(new OkHttpClient(), new ObjectMapper(), c);
        assertFalse(off.enabled());
        assertTrue(off.library("daniele").isEmpty());
    }
}
