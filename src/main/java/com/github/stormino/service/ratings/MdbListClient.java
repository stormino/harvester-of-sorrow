package com.github.stormino.service.ratings;

import com.github.stormino.model.DownloadTask.ContentType;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

/** Asks MDBList for a title's Rotten Tomatoes scores, by TMDB id. */
public class MdbListClient {

    /** MDBList said no more today (HTTP 429) or refused the key (401/403). */
    public static class Refused extends IOException {
        public final int status;

        Refused(int status, String message) {
            super(message);
            this.status = status;
        }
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

    /** The scores, {@link TitleRating#NONE} when MDBList does not know the title or has no score. */
    public TitleRating fetch(ContentType type, int tmdbId) throws IOException {
        HttpUrl url = base.newBuilder().addPathSegment("tmdb").addPathSegment(type == ContentType.TV ? "show" : "movie")
                .addPathSegment(String.valueOf(tmdbId)).addQueryParameter("apikey", apiKey).build();
        try (Response r = http.newCall(new Request.Builder().url(url).header("Accept", "application/json").build()).execute()) {
            String body = r.body() == null ? "" : r.body().string();
            if (r.code() == 404) {
                return TitleRating.NONE;
            }
            if (r.code() == 429 || r.code() == 401 || r.code() == 403) {
                throw new Refused(r.code(), "MDBList answered " + r.code() + ": " + abbreviate(body));
            }
            if (!r.isSuccessful()) {
                throw new IOException("MDBList answered " + r.code());
            }
            return parse(json.readTree(body));
        }
    }

    static TitleRating parse(JsonNode n) {
        Integer critics = null;
        Integer audience = null;
        for (JsonNode r : n.path("ratings")) {
            String source = r.path("source").asString("");
            Integer v = percent(r);
            if (source.equals("tomatoes")) {
                critics = v;
            } else if (source.equals("popcorn")) {
                audience = v;
            }
        }
        return new TitleRating(critics, audience);
    }

    /** The 0..100 value, or null when MDBList has none (null, 0 with no votes, out of range). */
    private static Integer percent(JsonNode r) {
        JsonNode v = r.path("value").isNumber() ? r.path("value") : r.path("score");
        if (!v.isNumber()) {
            return null;
        }
        int x = (int) Math.round(v.asDouble());
        if (x < 0 || x > 100 || (x == 0 && r.path("votes").asInt(0) == 0)) {
            return null;
        }
        return x;
    }

    private static String abbreviate(String s) {
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }
}
