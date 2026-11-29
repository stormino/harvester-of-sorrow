package com.github.stormino.service.suggest;

import com.github.stormino.config.AppProperties;
import com.github.stormino.model.DownloadTask.ContentType;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The TMDB calls suggestions need, straight on the v3 JSON API: a title with its keywords, credits,
 * recommendations and similar titles in one request, a film collection, a person's work and
 * Discover. Answers are cached for a few days (they rarely change and the nightly run asks again).
 */
@Slf4j
public class TmdbCatalog {

    static final String POSTER_BASE = "https://image.tmdb.org/t/p/w342";
    static final String BACKDROP_BASE = "https://image.tmdb.org/t/p/w1280";
    private static final Duration TTL = Duration.ofDays(3);

    private final OkHttpClient http;
    private final ObjectMapper json;
    private final HttpUrl base;
    private final String apiKey;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(Object value, Instant at) {
    }

    public TmdbCatalog(OkHttpClient http, ObjectMapper json, AppProperties properties) {
        this(http, json, "https://api.themoviedb.org/3/", properties.getTmdb().getApiKey());
    }

    TmdbCatalog(OkHttpClient http, ObjectMapper json, String baseUrl, String apiKey) {
        this.http = http;
        this.json = json;
        this.base = HttpUrl.get(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey.strip();
    }

    public boolean available() {
        return !apiKey.isEmpty();
    }

    /** The title with what it is about, who made it, and its neighbours. */
    public Optional<TitleDetails> details(ContentType type, int tmdbId) {
        boolean tv = type == ContentType.TV;
        return cached("d:" + type + ":" + tmdbId, () -> get((tv ? "tv/" : "movie/") + tmdbId,
                Map.of("append_to_response", tv ? "keywords,aggregate_credits,recommendations,similar"
                        : "keywords,credits,recommendations,similar"))
                .map(n -> parseDetails(type, n)));
    }

    /** Every film of a collection (e.g. "The Bourne Collection"). */
    public List<Candidate> collection(int collectionId) {
        return this.<List<Candidate>>cached("c:" + collectionId, () -> get("collection/" + collectionId, Map.of())
                .map(n -> candidates(n.path("parts"), null))).orElse(List.of());
    }

    /** What a person directed, created or wrote (for makers) or acted in (for cast). */
    public List<Candidate> work(TitleDetails.Person person) {
        return this.<List<Candidate>>cached("p:" + person.id() + ":" + person.maker(), () -> get("person/" + person.id()
                + "/combined_credits", Map.of()).map(n -> {
                    List<Candidate> out = new ArrayList<>();
                    if (person.maker()) {
                        for (JsonNode c : n.path("crew")) {
                            String job = c.path("job").asString("");
                            if (job.equals("Director") || job.equals("Creator") || job.equals("Screenplay")
                                    || job.equals("Writer") || job.equals("Executive Producer") && c.path("media_type").asString("").equals("tv")) {
                                candidate(c, null).ifPresent(out::add);
                            }
                        }
                    } else {
                        for (JsonNode c : n.path("cast")) {
                            // Leading roles only: a cameo says little about taste
                            if (c.path("order").asInt(99) <= 3 || c.path("episode_count").asInt(0) >= 6) {
                                candidate(c, null).ifPresent(out::add);
                            }
                        }
                    }
                    return dedupe(out);
                })).orElse(List.of());
    }

    /** TMDB Discover with raw query parameters ("with_keywords", "vote_count.gte", ...). */
    public List<Candidate> discover(ContentType type, Map<String, String> params) {
        String path = type == ContentType.TV ? "discover/tv" : "discover/movie";
        return this.<List<Candidate>>cached("q:" + path + ":" + new java.util.TreeMap<>(params), () -> get(path, params)
                .map(n -> candidates(n.path("results"), type))).orElse(List.of());
    }

    private TitleDetails parseDetails(ContentType type, JsonNode n) {
        boolean tv = type == ContentType.TV;
        Candidate title = candidate(n, type).orElseThrow();
        List<Integer> genreIds = new ArrayList<>();
        List<TitleDetails.Feature> genres = new ArrayList<>();
        for (JsonNode g : n.path("genres")) {
            genres.add(new TitleDetails.Feature(g.path("id").asInt(), g.path("name").asString("")));
            genreIds.add(g.path("id").asInt());
        }
        List<String> countries = new ArrayList<>();
        for (JsonNode c : tv ? n.path("origin_country") : n.path("production_countries")) {
            countries.add(tv ? c.asString("") : c.path("iso_3166_1").asString(""));
        }
        title = new Candidate(title.type(), title.tmdbId(), title.title(), title.originalTitle(), title.year(),
                title.releaseDate(), title.overview(), title.posterUrl(), title.backdropUrl(), title.popularity(), title.voteAverage(),
                title.voteCount(), genreIds.isEmpty() ? title.genreIds() : genreIds, title.originalLanguage(),
                countries.isEmpty() ? title.countries() : countries);

        List<TitleDetails.Feature> keywords = new ArrayList<>();
        for (JsonNode k : n.path("keywords").path(tv ? "results" : "keywords")) {
            keywords.add(new TitleDetails.Feature(k.path("id").asInt(), k.path("name").asString("")));
        }

        Set<TitleDetails.Person> people = new LinkedHashSet<>();
        for (JsonNode c : n.path("created_by")) {
            people.add(new TitleDetails.Person(c.path("id").asInt(), c.path("name").asString(""), "creator"));
        }
        JsonNode credits = n.path(tv ? "aggregate_credits" : "credits");
        for (JsonNode c : credits.path("crew")) {
            String job = tv ? firstJob(c) : c.path("job").asString("");
            String role = switch (job) {
                case "Director" -> tv ? null : "director";
                case "Screenplay", "Writer", "Novel" -> tv ? null : "writer";
                default -> null;
            };
            if (role != null) {
                people.add(new TitleDetails.Person(c.path("id").asInt(), c.path("name").asString(""), role));
            }
        }
        int billed = 0;
        for (JsonNode c : credits.path("cast")) {
            if (billed++ >= 5) {
                break;
            }
            people.add(new TitleDetails.Person(c.path("id").asInt(), c.path("name").asString(""), "cast"));
        }

        JsonNode col = n.path("belongs_to_collection");
        TitleDetails.Feature collection = col.isObject()
                ? new TitleDetails.Feature(col.path("id").asInt(), col.path("name").asString("")) : null;
        return new TitleDetails(title, genres, keywords, List.copyOf(people), collection,
                candidates(n.path("recommendations").path("results"), type),
                candidates(n.path("similar").path("results"), type));
    }

    private static String firstJob(JsonNode crew) {
        for (JsonNode j : crew.path("jobs")) {
            return j.path("job").asString("");
        }
        return "";
    }

    static List<Candidate> candidates(JsonNode list, ContentType type) {
        List<Candidate> out = new ArrayList<>();
        for (JsonNode n : list) {
            candidate(n, type).ifPresent(out::add);
        }
        return dedupe(out);
    }

    /** One title from any TMDB list; empty for people, adult titles and entries without a name. */
    static Optional<Candidate> candidate(JsonNode n, ContentType type) {
        ContentType t = type;
        if (t == null) {
            String media = n.path("media_type").asString("");
            t = media.equals("tv") ? ContentType.TV : media.equals("movie") ? ContentType.MOVIE : null;
        }
        if (t == null || n.path("adult").asBoolean(false) || !n.has("id")) {
            return Optional.empty();
        }
        boolean tv = t == ContentType.TV;
        String title = n.path(tv ? "name" : "title").asString("");
        if (title.isBlank()) {
            return Optional.empty();
        }
        String date = n.path(tv ? "first_air_date" : "release_date").asString("");
        Integer year = date.length() >= 4 && date.substring(0, 4).matches("\\d{4}") ? Integer.parseInt(date.substring(0, 4)) : null;
        String poster = n.path("poster_path").asString("");
        String backdrop = n.path("backdrop_path").asString("");
        List<Integer> genres = new ArrayList<>();
        for (JsonNode g : n.path("genre_ids")) {
            genres.add(g.asInt());
        }
        List<String> countries = new ArrayList<>();
        for (JsonNode c : n.path("origin_country")) {
            countries.add(c.asString(""));
        }
        String overview = n.path("overview").asString("");
        return Optional.of(new Candidate(t, n.path("id").asInt(), title,
                n.path(tv ? "original_name" : "original_title").asString(null), year, date.isEmpty() ? null : date,
                overview.isBlank() ? null : overview, poster.isEmpty() ? null : POSTER_BASE + poster,
                backdrop.isEmpty() ? null : BACKDROP_BASE + backdrop,
                n.path("popularity").asDouble(0), n.path("vote_average").asDouble(0), n.path("vote_count").asInt(0),
                genres, n.path("original_language").asString(null), countries));
    }

    private static List<Candidate> dedupe(List<Candidate> in) {
        Map<String, Candidate> seen = new java.util.LinkedHashMap<>();
        in.forEach(c -> seen.putIfAbsent(c.key(), c));
        return List.copyOf(seen.values());
    }

    @SuppressWarnings("unchecked")
    private <T> Optional<T> cached(String key, java.util.function.Supplier<Optional<T>> load) {
        Cached c = cache.get(key);
        if (c != null && c.at().plus(TTL).isAfter(Instant.now())) {
            return Optional.ofNullable((T) c.value());
        }
        Optional<T> v = load.get();
        v.ifPresent(x -> cache.put(key, new Cached(x, Instant.now())));
        return v;
    }

    private Optional<JsonNode> get(String path, Map<String, String> params) {
        if (!available()) {
            return Optional.empty();
        }
        HttpUrl.Builder url = base.newBuilder().addPathSegments(path)
                .addQueryParameter("api_key", apiKey).addQueryParameter("language", "en-US");
        params.forEach(url::addQueryParameter);
        try (Response r = http.newCall(new Request.Builder().url(url.build()).build()).execute()) {
            if (!r.isSuccessful()) {
                log.debug("TMDB {} answered {}", path, r.code());
                return Optional.empty();
            }
            return Optional.of(json.readTree(r.body().string()));
        } catch (IOException | RuntimeException e) {
            log.warn("TMDB {} failed: {}", path, e.getMessage());
            return Optional.empty();
        }
    }
}
