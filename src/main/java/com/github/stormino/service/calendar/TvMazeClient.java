package com.github.stormino.service.calendar;

import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** TVmaze (free, no key): a show's episodes with their exact air time. At most 20 requests per 10 s. */
@Slf4j
public class TvMazeClient {

    public record Episode(int season, int number, String name, LocalDate airDate, Instant airstamp) {
    }

    private final OkHttpClient http;
    private final ObjectMapper json;
    private final HttpUrl base;
    private final long retryMs;

    public TvMazeClient(OkHttpClient http, ObjectMapper json, HttpUrl base, long retryMs) {
        this.http = http;
        this.json = json;
        this.base = base;
        this.retryMs = retryMs;
    }

    /** TVmaze's id of a show, by its IMDb id or TheTVDB id. */
    public Optional<Integer> lookup(String imdbId, Integer tvdbId) throws IOException {
        if (imdbId != null) {
            Optional<Integer> id = lookup("imdb", imdbId);
            if (id.isPresent()) {
                return id;
            }
        }
        return tvdbId != null ? lookup("thetvdb", String.valueOf(tvdbId)) : Optional.empty();
    }

    private Optional<Integer> lookup(String key, String value) throws IOException {
        return get(base.newBuilder().addPathSegments("lookup/shows").addQueryParameter(key, value).build())
                .map(n -> n.path("id").asInt(0)).filter(id -> id > 0);
    }

    /** Every regular episode TVmaze lists, aired and announced. */
    public List<Episode> episodes(int showId) throws IOException {
        List<Episode> out = new ArrayList<>();
        Optional<JsonNode> n = get(base.newBuilder().addPathSegments("shows/" + showId + "/episodes").build());
        for (JsonNode e : n.orElse(json.createArrayNode())) {
            if (!e.path("type").asString("regular").equals("regular") || !e.path("number").isNumber()) {
                continue;
            }
            LocalDate date = null;
            Instant stamp = null;
            try {
                String d = e.path("airdate").asString("");
                date = d.isEmpty() ? null : LocalDate.parse(d);
                String s = e.path("airstamp").asString("");
                stamp = s.isEmpty() ? null : OffsetDateTime.parse(s).toInstant();
            } catch (RuntimeException ignored) {
                // no date yet
            }
            String name = e.path("name").asString("").strip();
            out.add(new Episode(e.path("season").asInt(), e.path("number").asInt(), name.isEmpty() || name.matches("(?i)episode \\d+") ? null : name,
                    date, stamp));
        }
        return out;
    }

    private Optional<JsonNode> get(HttpUrl url) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try (Response r = http.newCall(new Request.Builder().url(url).header("Accept", "application/json").build()).execute()) {
                if (r.code() == 429 && attempt < 3) {
                    sleep(retryMs * (attempt + 1));
                    continue;
                }
                if (r.code() == 404) {
                    return Optional.empty();
                }
                if (!r.isSuccessful()) {
                    throw new IOException("TVmaze answered " + r.code());
                }
                return Optional.of(json.readTree(r.body().string()));
            }
        }
    }

    private static void sleep(long ms) throws IOException {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }
}
