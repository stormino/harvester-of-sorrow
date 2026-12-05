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

    public TmdbCatalog(OkHttpClient http, ObjectMapper json, String baseUrl, String apiKey) {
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

    static final String PROFILE_BASE = "https://image.tmdb.org/t/p/w185";
    private static final int CAST = 15;
    private static final java.util.Set<String> WRITING_JOBS = java.util.Set.of("Screenplay", "Writer", "Story", "Novel", "Author");

    /** Plot, facts and people for a title's panel. */
    public Optional<com.github.stormino.service.about.TitleAbout> about(ContentType type, int tmdbId) {
        boolean tv = type == ContentType.TV;
        return cached("about:" + type + ":" + tmdbId, () -> get((tv ? "tv/" : "movie/") + tmdbId,
                Map.of("append_to_response", tv ? "aggregate_credits" : "credits"))
                .map(n -> parseAbout(tv, n)));
    }

    static com.github.stormino.service.about.TitleAbout parseAbout(boolean tv, JsonNode n) {
        List<String> genres = names(n.path("genres"));
        Integer runtime = tv
                ? (n.path("episode_run_time").isEmpty() ? null : positive(n.path("episode_run_time").get(0).asInt(0)))
                : positive(n.path("runtime").asInt(0));
        List<String> countries = names(n.path("production_countries"));
        if (countries.isEmpty()) {
            for (JsonNode c : n.path("origin_country")) {
                countries.add(c.asString(""));
            }
        }
        String lang = n.path("original_language").asString("");
        String language = null;
        for (JsonNode l : n.path("spoken_languages")) {
            if (l.path("iso_639_1").asString("").equals(lang)) {
                language = text(l.path("english_name"));
            }
        }
        JsonNode credits = n.path(tv ? "aggregate_credits" : "credits");
        List<String> directors = new ArrayList<>();
        List<String> writers = new ArrayList<>();
        if (tv) {
            directors.addAll(names(n.path("created_by")));
        }
        for (JsonNode c : credits.path("crew")) {
            String name = text(c.path("name"));
            if (name == null) {
                continue;
            }
            if (!tv && "Director".equals(c.path("job").asString("")) && !directors.contains(name)) {
                directors.add(name);
            }
            boolean writes = tv
                    ? c.path("jobs").valueStream().anyMatch(j -> WRITING_JOBS.contains(j.path("job").asString("")))
                    : WRITING_JOBS.contains(c.path("job").asString(""));
            if (writes && !writers.contains(name) && !directors.contains(name) && writers.size() < 4) {
                writers.add(name);
            }
        }
        List<com.github.stormino.service.about.TitleAbout.CastMember> cast = new ArrayList<>();
        for (JsonNode c : credits.path("cast")) {
            if (cast.size() >= CAST) {
                break;
            }
            String character = tv
                    ? c.path("roles").valueStream().map(r -> text(r.path("character"))).filter(java.util.Objects::nonNull)
                            .findFirst().orElse(null)
                    : text(c.path("character"));
            String photo = text(c.path("profile_path"));
            cast.add(new com.github.stormino.service.about.TitleAbout.CastMember(c.path("name").asString(""),
                    character, photo == null ? null : PROFILE_BASE + photo,
                    tv ? positive(c.path("total_episode_count").asInt(0)) : null));
        }
        return new com.github.stormino.service.about.TitleAbout(
                text(n.path("tagline")), text(n.path("overview")), genres, runtime,
                text(n.path(tv ? "first_air_date" : "release_date")), tv ? text(n.path("last_air_date")) : null,
                text(n.path("status")),
                tv ? positive(n.path("number_of_seasons").asInt(0)) : null,
                tv ? positive(n.path("number_of_episodes").asInt(0)) : null,
                tv ? names(n.path("networks")) : List.of(), countries,
                text(n.path(tv ? "original_name" : "original_title")), language, directors, writers, cast);
    }

    private static List<String> names(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode x : array) {
            String name = text(x.path("name"));
            if (name != null && !out.contains(name)) {
                out.add(name);
            }
        }
        return out;
    }

    private static String text(JsonNode n) {
        String s = n.isMissingNode() || n.isNull() ? "" : n.asString("").strip();
        return s.isEmpty() ? null : s;
    }

    private static Integer positive(int v) {
        return v > 0 ? v : null;
    }

    /**
     * A show's ids elsewhere and its next and last episodes (TMDB knows only their dates).
     *
     * @param episodes the last aired and the next episode, when TMDB knows them
     */
    public record TvInfo(String name, String posterUrl, String imdbId, Integer tvdbId, List<TvEpisode> episodes) {
    }

    public record TvEpisode(int season, int episode, String name, java.time.LocalDate airDate) {
    }

    public Optional<TvInfo> tvInfo(int tmdbId) {
        return cached("tv:" + tmdbId, () -> get("tv/" + tmdbId, Map.of("append_to_response", "external_ids")).map(n -> {
            List<TvEpisode> eps = new ArrayList<>();
            for (String k : List.of("last_episode_to_air", "next_episode_to_air")) {
                JsonNode e = n.path(k);
                java.time.LocalDate d = date(e.path("air_date").asString(""));
                if (d != null) {
                    eps.add(new TvEpisode(e.path("season_number").asInt(), e.path("episode_number").asInt(),
                            blankToNull(e.path("name").asString("")), d));
                }
            }
            JsonNode ids = n.path("external_ids");
            String poster = n.path("poster_path").asString("");
            int tvdb = ids.path("tvdb_id").asInt(0);
            return new TvInfo(n.path("name").asString(""), poster.isEmpty() ? null : POSTER_BASE + poster,
                    blankToNull(ids.path("imdb_id").asString("")), tvdb > 0 ? tvdb : null, eps);
        }));
    }

    /**
     * When a film comes out: digitally (when it can usually be downloaded) and in cinemas, Italian dates first.
     */
    public record Releases(String title, String posterUrl, java.time.LocalDate digital, java.time.LocalDate cinema) {
    }

    public Optional<Releases> releases(int tmdbId) {
        return cached("rel:" + tmdbId, () -> get("movie/" + tmdbId, Map.of("append_to_response", "release_dates")).map(n -> {
            java.time.LocalDate digital = null;
            java.time.LocalDate digitalIt = null;
            java.time.LocalDate cinemaIt = null;
            for (JsonNode country : n.path("release_dates").path("results")) {
                boolean it = country.path("iso_3166_1").asString("").equals("IT");
                for (JsonNode r : country.path("release_dates")) {
                    java.time.LocalDate d = date(r.path("release_date").asString(""));
                    int type = r.path("type").asInt();
                    if (d == null) {
                        continue;
                    }
                    if (type == 4) {
                        digital = digital == null || d.isBefore(digital) ? d : digital;
                        if (it) {
                            digitalIt = digitalIt == null || d.isBefore(digitalIt) ? d : digitalIt;
                        }
                    } else if (it && (type == 2 || type == 3)) {
                        cinemaIt = cinemaIt == null || d.isBefore(cinemaIt) ? d : cinemaIt;
                    }
                }
            }
            String poster = n.path("poster_path").asString("");
            java.time.LocalDate primary = date(n.path("release_date").asString(""));
            return new Releases(n.path("title").asString(""), poster.isEmpty() ? null : POSTER_BASE + poster,
                    digitalIt != null ? digitalIt : digital, cinemaIt != null ? cinemaIt : primary);
        }));
    }

    /** "2026-12-04T00:00:00.000Z" or "2026-12-04" → the date. */
    private static java.time.LocalDate date(String s) {
        if (s == null || s.length() < 10) {
            return null;
        }
        try {
            return java.time.LocalDate.parse(s.substring(0, 10));
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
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
