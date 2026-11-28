package com.github.stormino.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Suggestions API v1")
class SuggestionsApiIT extends AbstractApiIT {

    @BeforeEach
    void clean() {
        jdbc.execute("DELETE FROM user_activity");
        jdbc.execute("DELETE FROM suggestion_feedback");
        jdbc.execute("DELETE FROM suggestion_snapshot");
    }

    private static HttpEntity<String> as(String user, String body) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        h.set("Remote-User", user);
        return new HttpEntity<>(body, h);
    }

    @Test
    @DisplayName("searches and opened titles are kept per user; opening again moves the title to now")
    void activity() {
        assertThat(rest.exchange("/api/v1/activity/search", HttpMethod.POST, as("anna", "{\"query\":\"slow horses\"}"), Void.class)
                .getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        String open = "{\"contentType\":\"TV\",\"tmdbId\":95480,\"title\":\"Slow Horses\"}";
        rest.exchange("/api/v1/activity/open", HttpMethod.POST, as("anna", open), Void.class);
        rest.exchange("/api/v1/activity/open", HttpMethod.POST, as("anna", open), Void.class);
        rest.exchange("/api/v1/activity/open", HttpMethod.POST, as("bob", open), Void.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_activity WHERE user_name = 'anna'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_activity WHERE user_name = 'bob'", Integer.class)).isEqualTo(1);

        ResponseEntity<String> bad = rest.exchange("/api/v1/activity/open", HttpMethod.POST,
                as("anna", "{\"contentType\":\"TV\",\"tmdbId\":-1}"), String.class);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    @DisplayName("feedback is saved per user and can be taken back; without TMDB the tab says what is missing")
    void feedback() {
        ResponseEntity<String> r = rest.exchange("/api/v1/suggestions/feedback", HttpMethod.POST,
                as("anna", "{\"contentType\":\"MOVIE\",\"tmdbId\":603,\"verdict\":\"DISMISS\",\"title\":\"The Matrix\"}"), String.class);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("SELECT verdict FROM suggestion_feedback WHERE user_name = 'anna'", String.class))
                .isEqualTo("DISMISS");
        rest.exchange("/api/v1/suggestions/feedback", HttpMethod.POST,
                as("anna", "{\"contentType\":\"MOVIE\",\"tmdbId\":603,\"verdict\":\"LIKE\"}"), String.class);
        assertThat(jdbc.queryForObject("SELECT verdict FROM suggestion_feedback WHERE user_name = 'anna'", String.class))
                .isEqualTo("LIKE");

        rest.exchange("/api/v1/suggestions/feedback/MOVIE/603", HttpMethod.DELETE, as("anna", null), String.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM suggestion_feedback", Integer.class)).isZero();

        ResponseEntity<String> view = rest.exchange("/api/v1/suggestions", HttpMethod.GET, as("anna", null), String.class);
        assertThat(view.getStatusCode()).isEqualTo(HttpStatus.OK);
        if (System.getenv("TMDB_API_KEY") == null) {
            assertThat(view.getBody()).contains("\"status\":\"UNAVAILABLE\"").contains("TMDB_API_KEY");
        }
    }
}
