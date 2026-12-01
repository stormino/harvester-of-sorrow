package com.github.stormino.service.ratings;

import com.github.stormino.model.DownloadTask.ContentType;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Asks MDBList for titles' scores, by TMDB id, up to {@link #MAX_BATCH} titles in one request. */
public class MdbListClient {

    /** MDBList's limit of titles per request. */
    public static final int MAX_BATCH = 200;
    private static final MediaType JSON = MediaType.get("application/json");

    /** MDBList said no more today (HTTP 429) or refused the key (401/403). */
    public static class Refused extends IOException {
        public final int status;

        Refused(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    /**
     * One answer.
     *
     * @param found     what MDBList knows, by TMDB id; the titles it does not know are missing
     * @param remaining requests left today according to MDBList, null when it did not say
     */
    public record Batch(Map<Integer, TitleRating> found, Integer remaining) {
    }

    private final OkHttpClient http;
    private final ObjectMapper json;
    private final HttpUrl base;
    private final String apiKey;

    public MdbListClient(OkHttpClient http, ObjectMapper json, HttpUrl base, String apiKey) {
        this.http = http;
        this.json = json;
        this.base = base;
        this.apiKey = apiKey == null ? "" : apiKey.strip();
    }

    public Batch fetch(ContentType type, Collection<Integer> tmdbIds) throws IOException {
        if (tmdbIds.size() > MAX_BATCH) {
            throw new IllegalArgumentException("At most " + MAX_BATCH + " titles per request");
        }
        HttpUrl url = base.newBuilder().addPathSegment("tmdb").addPathSegment(type == ContentType.TV ? "show" : "movie")
                .addQueryParameter("apikey", apiKey).build();
        String body = json.writeValueAsString(Map.of("ids", List.copyOf(tmdbIds)));
        Request req = new Request.Builder().url(url).header("Accept", "application/json")
                .post(RequestBody.create(body, JSON)).build();
        try (Response r = http.newCall(req).execute()) {
            String text = r.body() == null ? "" : r.body().string();
            if (r.code() == 429 || r.code() == 401 || r.code() == 403) {
                throw new Refused(r.code(), "MDBList answered " + r.code() + ": " + abbreviate(text));
            }
            if (r.code() == 404) {
                return new Batch(Map.of(), remaining(r));
            }
            if (!r.isSuccessful()) {
                throw new IOException("MDBList answered " + r.code());
            }
            Map<Integer, TitleRating> found = new HashMap<>();
            for (JsonNode n : json.readTree(text)) {
                int id = n.path("ids").path("tmdb").asInt(0);
                if (id > 0) {
                    found.put(id, parse(n));
                }
            }
            return new Batch(found, remaining(r));
        }
    }

    static TitleRating parse(JsonNode n) {
        Integer tomatoes = null, popcorn = null, imdb = null, imdbVotes = null, metacritic = null, letterboxd = null;
        for (JsonNode r : n.path("ratings")) {
            switch (r.path("source").asString("")) {
                // RT and Metacritic give 0..100 values; IMDb (8.7) and Letterboxd (4.2) only as "score" (87, 84)
                case "tomatoes" -> tomatoes = percent(r, true);
                case "popcorn" -> popcorn = percent(r, true);
                case "metacritic" -> metacritic = percent(r, true);
                case "letterboxd" -> letterboxd = percent(r, false);
                case "imdb" -> {
                    imdb = percent(r, false);
                    imdbVotes = imdb == null || !r.path("votes").isNumber() ? null : r.path("votes").asInt();
                }
                default -> {
                }
            }
        }
        Integer score = n.path("score").isNumber() && n.path("score").asInt() > 0 ? n.path("score").asInt() : null;
        Integer age = n.path("age_rating").isNumber() && n.path("age_rating").asInt() > 0 ? n.path("age_rating").asInt() : null;
        String awards = n.path("awards").asString("").strip();
        return new TitleRating(tomatoes, popcorn, imdb, imdbVotes, metacritic, letterboxd, score, age,
                awards.isEmpty() ? null : awards);
    }

    /** The 0..100 score, or null when there is none (null, 0 with no votes, out of range). */
    private static Integer percent(JsonNode r, boolean valueIsPercent) {
        JsonNode v = r.path("score").isNumber() ? r.path("score") : valueIsPercent ? r.path("value") : r.path("score");
        if (!v.isNumber()) {
            return null;
        }
        int x = (int) Math.round(v.asDouble());
        if (x < 0 || x > 100 || (x == 0 && r.path("votes").asInt(0) == 0)) {
            return null;
        }
        return x;
    }

    private static Integer remaining(Response r) {
        try {
            String h = r.header("x-ratelimit-remaining");
            return h == null ? null : Integer.valueOf(h.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String abbreviate(String s) {
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }
}
