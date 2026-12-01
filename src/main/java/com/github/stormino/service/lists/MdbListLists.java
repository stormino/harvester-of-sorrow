package com.github.stormino.service.lists;

import com.github.stormino.model.DownloadTask.ContentType;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.MissingNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** MDBList's lists: search, the most liked, one list's details and its titles. */
public class MdbListLists {

    private final OkHttpClient http;
    private final ObjectMapper json;
    private final HttpUrl base;
    private final String apiKey;

    public MdbListLists(OkHttpClient http, ObjectMapper json, HttpUrl base, String apiKey) {
        this.http = http;
        this.json = json;
        this.base = base;
        this.apiKey = apiKey == null ? "" : apiKey.strip();
    }

    /** Public lists whose name matches; the most liked ones when the query is blank. */
    public List<ListInfo> search(String query) throws IOException {
        HttpUrl url = query == null || query.isBlank()
                ? url("lists", "top").build()
                : url("lists", "search").addQueryParameter("query", query.strip()).build();
        List<ListInfo> out = new ArrayList<>();
        for (JsonNode n : get(url)) {
            info(n).ifPresent(out::add);
        }
        return out;
    }

    /** The lists of the user the API key belongs to. */
    public List<ListInfo> mine() throws IOException {
        List<ListInfo> out = new ArrayList<>();
        for (JsonNode n : get(url("lists", "user").build())) {
            info(n).ifPresent(out::add);
        }
        return out;
    }

    public Optional<ListInfo> info(int listId) throws IOException {
        JsonNode n = get(url("lists", String.valueOf(listId)).build());
        return info(n.isArray() ? n.path(0) : n);
    }

    /**
     * The first titles of a list (films and shows with a TMDB id).
     *
     * @param newestFirst by when they were added to the list, instead of the list's own order
     */
    public List<ListEntry> items(int listId, int limit, boolean newestFirst) throws IOException {
        HttpUrl.Builder b = url("lists", String.valueOf(listId), "items").addQueryParameter("limit", String.valueOf(limit))
                .addQueryParameter("append_to_response", "poster,description,genres,ratings");
        if (newestFirst) {
            b.addQueryParameter("sort", "added").addQueryParameter("order", "desc");
        }
        JsonNode n = get(b.build());
        List<ListEntry> out = new ArrayList<>();
        for (String group : List.of("movies", "shows")) {
            for (JsonNode e : n.path(group)) {
                entry(e).ifPresent(out::add);
            }
        }
        if (n.isArray()) { // unified lists
            for (JsonNode e : n) {
                entry(e).ifPresent(out::add);
            }
        }
        return out;
    }

    static Optional<ListInfo> info(JsonNode n) {
        int id = n.path("id").asInt(0);
        String name = n.path("name").asString("").strip();
        if (id <= 0 || name.isEmpty()) {
            return Optional.empty();
        }
        String type = n.path("mediatype").asString("");
        String description = n.path("description").asString("").strip();
        return Optional.of(new ListInfo(id, name, blankToNull(n.path("user_name").asString("")),
                type.equals("movie") || type.equals("show") ? type : null, n.path("items").asInt(0),
                n.path("likes").asInt(0), description.isEmpty() ? null : description));
    }

    static Optional<ListEntry> entry(JsonNode e) {
        int tmdb = e.path("ids").path("tmdb").asInt(e.path("id").asInt(0));
        String type = e.path("mediatype").asString("");
        String title = e.path("title").asString("").strip();
        if (tmdb <= 0 || title.isEmpty() || !(type.equals("movie") || type.equals("show"))) {
            return Optional.empty();
        }
        Double rating = null;
        int votes = 0;
        Integer score = null;
        for (JsonNode r : e.path("ratings")) {
            String source = r.path("source").asString("");
            if (source.equals("tmdb") && r.path("score").isNumber() && r.path("score").asInt() > 0) {
                rating = r.path("score").asInt() / 10.0;
                votes = r.path("votes").asInt(0);
            } else if (source.equals("mdblist") && r.path("score").isNumber() && r.path("score").asInt() > 0) {
                score = r.path("score").asInt();
            }
        }
        List<String> genres = new ArrayList<>();
        e.path("genres").forEach(g -> genres.add(g.isString() ? g.asString() : g.path("title").asString("")));
        String poster = blankToNull(e.path("poster").asString(""));
        if (poster != null) {
            poster = poster.replace("/t/p/w200/", "/t/p/w342/");
        }
        int year = e.path("release_year").asInt(0);
        return Optional.of(new ListEntry(type.equals("show") ? ContentType.TV : ContentType.MOVIE, tmdb, title,
                year > 0 ? year : null, blankToNull(e.path("release_date").asString("")), poster,
                blankToNull(e.path("description").asString("")), genres.stream().filter(g -> !g.isBlank()).toList(),
                blankToNull(e.path("language").asString("")), rating, votes, score));
    }

    private HttpUrl.Builder url(String... segments) {
        HttpUrl.Builder b = base.newBuilder();
        for (String s : segments) {
            b.addPathSegment(s);
        }
        return b.addQueryParameter("apikey", apiKey);
    }

    private JsonNode get(HttpUrl url) throws IOException {
        try (Response r = http.newCall(new Request.Builder().url(url).header("Accept", "application/json").build()).execute()) {
            String body = r.body() == null ? "" : r.body().string();
            if (r.code() == 404) {
                return MissingNode.getInstance(); // no such list: nothing in it
            }
            if (!r.isSuccessful()) {
                throw new IOException("MDBList answered " + r.code());
            }
            return json.readTree(body);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
