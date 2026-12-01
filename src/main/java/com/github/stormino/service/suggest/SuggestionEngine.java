package com.github.stormino.service.suggest;

import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.service.ratings.TitleRating;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Turns what a user watched, loved, saved and looked at into rows of titles they don't know yet.
 *
 * <ol>
 *   <li><b>Taste profile.</b> Every known title (weighted by the signal and its age) adds its genres,
 *       keywords, makers, cast, language, country and decade to a weighted feature vector; dismissed
 *       titles build a second, negative one.</li>
 *   <li><b>Candidates</b> from several angles: TMDB recommendations and similar titles of the strongest
 *       titles, other work of the people who keep coming back, the rest of started film collections,
 *       Discover on the favourite themes (best rated first), acclaimed titles in languages the user
 *       rarely watches, and what comes out soon.</li>
 *   <li><b>Score</b> = how well it matches the profile, how many angles found it, how good it is
 *       (TMDB rating with few votes pulled to the middle, blended with critics' and MDBList's scores
 *       when known) and how little known it is, minus how much it looks like what was dismissed.
 *       Titles that critics and audiences both found weak are dropped.</li>
 *   <li><b>Rows</b>, each title once, picked for variety (not twelve spy shows in a row).</li>
 * </ol>
 */
@Slf4j
public class SuggestionEngine {

    static final int SEEDS = 60;
    static final int NEIGHBOUR_SEEDS = 25;
    static final int ROW = 14;
    static final int REFINE = 220;

    /** TMDB's movie and TV genres. */
    static final Map<Integer, String> GENRES = Map.ofEntries(
            Map.entry(28, "Action"), Map.entry(12, "Adventure"), Map.entry(16, "Animation"), Map.entry(35, "Comedy"),
            Map.entry(80, "Crime"), Map.entry(99, "Documentary"), Map.entry(18, "Drama"), Map.entry(10751, "Family"),
            Map.entry(14, "Fantasy"), Map.entry(36, "History"), Map.entry(27, "Horror"), Map.entry(10402, "Music"),
            Map.entry(9648, "Mystery"), Map.entry(10749, "Romance"), Map.entry(878, "Science Fiction"),
            Map.entry(10770, "TV Movie"), Map.entry(53, "Thriller"), Map.entry(10752, "War"), Map.entry(37, "Western"),
            Map.entry(10759, "Action & Adventure"), Map.entry(10762, "Kids"), Map.entry(10763, "News"),
            Map.entry(10764, "Reality"), Map.entry(10765, "Sci-Fi & Fantasy"), Map.entry(10766, "Soap"),
            Map.entry(10767, "Talk"), Map.entry(10768, "War & Politics"));
    /** Same idea, different id on the other side (movie ↔ TV), so a thriller fan's profile works for both. */
    private static final Map<Integer, Integer> GENRE_TWIN = Map.of(
            28, 10759, 12, 10759, 10759, 28, 14, 10765, 878, 10765, 10765, 878, 10752, 10768, 10768, 10752);
    /** Never suggested from the TV side: not something one discovers. */
    private static final Set<Integer> SKIP_GENRES = Set.of(10763, 10764, 10766, 10767);
    /** Languages with a strong output to look into for "Outside your bubble". */
    private static final List<String> WORLD = List.of("ko", "ja", "da", "sv", "no", "es", "fr", "de", "it", "tr", "he",
            "fa", "pt", "pl", "is", "fi", "nl", "zh", "hi", "th");

    private final TmdbCatalog tmdb;
    private final BiPredicate<ContentType, Integer> onVixSrc;
    private final Executor pool;
    /** Scores from MDBList (Rotten Tomatoes, Metacritic, …) by title key; may leave titles out. */
    private final Function<Collection<String>, Map<String, TitleRating>> critics;
    /** Popularity under which a title counts as little known: the lower 40% of this run's candidates. */
    private double gemPopularity = 30;

    public SuggestionEngine(TmdbCatalog tmdb, BiPredicate<ContentType, Integer> onVixSrc, Executor pool) {
        this(tmdb, onVixSrc, pool, keys -> Map.of());
    }

    public SuggestionEngine(TmdbCatalog tmdb, BiPredicate<ContentType, Integer> onVixSrc, Executor pool,
                            Function<Collection<String>, Map<String, TitleRating>> critics) {
        this.tmdb = tmdb;
        this.onVixSrc = onVixSrc;
        this.pool = pool;
        this.critics = critics;
    }

    /** One known title: all its signals together. */
    record Known(String key, ContentType type, int tmdbId, String title, double weight, Signal.Kind lead) {
    }

    /** Where a candidate came from. {@code anchor}: the seed title, person, keyword, collection or language. */
    record Prov(String kind, String anchor, String anchorName, double strength) {
    }

    static final class Pool {
        final Candidate c;
        final List<Prov> provs = new ArrayList<>();
        double support;
        TitleDetails details;
        /** MDBList's scores, null when unknown. */
        TitleRating rating;
        double match;
        double negative;
        double score;

        Pool(Candidate c) {
            this.c = c;
        }

        Candidate title() {
            return details != null ? details.title() : c;
        }

        boolean has(String kind) {
            return provs.stream().anyMatch(p -> p.kind().equals(kind));
        }

        Optional<Prov> best(String kind) {
            return provs.stream().filter(p -> p.kind().equals(kind)).max(Comparator.comparingDouble(Prov::strength));
        }
    }

    public Suggestions compute(List<Signal> signals, Instant now, LocalDate today) {
        Map<String, Known> known = merge(signals, now);
        List<Known> seeds = known.values().stream().filter(k -> k.weight() > 0)
                .sorted(Comparator.comparingDouble(Known::weight).reversed()).limit(SEEDS).toList();
        List<Known> dismissed = known.values().stream().filter(k -> k.weight() < 0).limit(30).toList();
        Map<String, Integer> basedOn = basedOn(signals);
        if (seeds.isEmpty()) {
            return new Suggestions(now, basedOn, List.of());
        }

        Map<String, TitleDetails> seedDetails = fetch(seeds.stream().map(k -> new Object[]{k.type(), k.tmdbId()}).toList());
        Map<String, TitleDetails> negDetails = fetch(dismissed.stream().map(k -> new Object[]{k.type(), k.tmdbId()}).toList());

        Profile taste = new Profile();
        for (Known k : seeds) {
            TitleDetails d = seedDetails.get(k.key());
            if (d != null) {
                taste.add(features(d), k.weight());
                taste.people(d, k);
                taste.names(d);
            }
        }
        Profile avoid = new Profile();
        for (Known k : dismissed) {
            TitleDetails d = negDetails.get(k.key());
            if (d != null) {
                avoid.add(features(d), -k.weight());
            }
        }

        Map<String, Pool> pool = new LinkedHashMap<>();
        gatherNeighbours(seeds, seedDetails, pool);
        gatherPeople(taste, pool);
        gatherCollections(seeds, seedDetails, pool);
        gatherThemes(taste, pool);
        gatherBubble(taste, pool, today);
        gatherSoon(taste, pool, today);
        pool.keySet().removeAll(known.keySet());
        pool.values().removeIf(p -> p.c.genreIds().stream().anyMatch(SKIP_GENRES::contains) || p.c.posterUrl() == null
                || !worthIt(p, today));
        double[] pops = pool.values().stream().mapToDouble(p -> p.c.popularity()).sorted().toArray();
        if (pops.length > 0) {
            gemPopularity = pops[(int) (pops.length * 0.4)];
        }

        // Cheap score on what the lists say, then the real one on the best (with keywords and people)
        pool.values().forEach(p -> score(p, taste, avoid, features(p.c), today));
        List<Pool> refine = pickToRefine(pool.values());
        Map<String, TitleDetails> details = fetch(refine.stream().map(p -> new Object[]{p.c.type(), p.c.tmdbId()}).toList());
        Map<String, TitleRating> ratings = ratings(refine);
        for (Pool p : refine) {
            p.details = details.get(p.c.key());
            p.rating = ratings.get(p.c.key());
            if (p.details != null) {
                score(p, taste, avoid, features(p.details), today);
            }
        }
        List<Pool> scored = refine.stream().filter(p -> p.details != null).toList();
        List<Pool> ranked = scored.stream().filter(p -> !weak(p, today))
                .sorted(Comparator.comparingDouble((Pool p) -> p.score).reversed()).toList();
        List<Suggestions.Row> rows = rows(ranked, seeds, taste, today);
        log.info("Suggestions: {} known titles, {} candidates, {} scored ({} with critics' scores, {} weak dropped), {} rows",
                known.size(), pool.size(), scored.size(), ratings.size(), scored.size() - ranked.size(), rows.size());
        return new Suggestions(now, basedOn, rows);
    }

    // ---- signals ----

    static Map<String, Known> merge(List<Signal> signals, Instant now) {
        Map<String, List<Signal>> byKey = signals.stream().collect(Collectors.groupingBy(Signal::key, LinkedHashMap::new,
                Collectors.toList()));
        Map<String, Known> out = new LinkedHashMap<>();
        byKey.forEach((key, list) -> {
            // A "less like this" or "not interested" outweighs anything else about the title
            OptionalDouble against = list.stream().mapToDouble(s -> s.kind().weight).filter(x -> x < 0).min();
            double w = against.isPresent() ? against.getAsDouble()
                    : list.stream().mapToDouble(s -> s.weight(now)).sum();
            Signal lead = list.stream().max(Comparator.comparingDouble(s -> s.kind().weight)).orElseThrow();
            String title = list.stream().map(Signal::title).filter(t -> t != null && !t.isBlank()).findFirst().orElse(null);
            out.put(key, new Known(key, lead.type(), lead.tmdbId(), title, Math.min(w, 6), lead.kind()));
        });
        return out;
    }

    static Map<String, Integer> basedOn(List<Signal> signals) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Signal.Kind k : Signal.Kind.values()) {
            int n = (int) signals.stream().filter(s -> s.kind() == k).map(Signal::key).distinct().count();
            if (n > 0) {
                out.put(k.name().toLowerCase(Locale.ROOT), n);
            }
        }
        return out;
    }

    // ---- features and profile ----

    /** Feature vector of a title from its details. */
    static Map<String, Double> features(TitleDetails d) {
        Map<String, Double> f = features(d.title());
        for (TitleDetails.Feature g : d.genres()) {
            genre(f, g.id());
        }
        double kw = d.keywords().isEmpty() ? 0 : 1.6 / Math.sqrt(d.keywords().size());
        for (TitleDetails.Feature k : d.keywords()) {
            f.put("k:" + k.id(), kw);
        }
        for (TitleDetails.Person p : d.people()) {
            f.merge("p:" + p.id(), p.maker() ? 1.3 : 0.45, Math::max);
        }
        if (d.collection() != null) {
            f.put("col:" + d.collection().id(), 1.0);
        }
        return f;
    }

    /** What any TMDB list says: genres, language, country, decade, film or show. */
    static Map<String, Double> features(Candidate c) {
        Map<String, Double> f = new HashMap<>();
        for (int g : c.genreIds()) {
            genre(f, g);
        }
        if (c.originalLanguage() != null) {
            f.put("l:" + c.originalLanguage(), 0.6);
        }
        for (String country : c.countries()) {
            f.put("c:" + country, 0.35);
        }
        if (c.year() != null) {
            f.put("d:" + (c.year() / 10 * 10), 0.3);
        }
        f.put("t:" + c.type(), 0.25);
        return f;
    }

    private static void genre(Map<String, Double> f, int id) {
        f.put("g:" + id, 0.9);
        Integer twin = GENRE_TWIN.get(id);
        if (twin != null) {
            f.putIfAbsent("g:" + twin, 0.6);
        }
    }

    static final class Profile {
        final Map<String, Double> w = new HashMap<>();
        final Map<String, String> names = new HashMap<>();
        /** person id → the seeds they are in, and their weight */
        final Map<Integer, PersonScore> people = new HashMap<>();

        record PersonScore(TitleDetails.Person person, List<String> seeds, double weight) {
        }

        void add(Map<String, Double> features, double weight) {
            features.forEach((k, v) -> w.merge(k, v * weight, Double::sum));
        }

        void people(TitleDetails d, Known seed) {
            for (TitleDetails.Person p : d.people()) {
                people.merge(p.id(), new PersonScore(p, List.of(seed.title() != null ? seed.title() : d.title().title()),
                                seed.weight() * (p.maker() ? 1 : 0.5)),
                        (a, b) -> new PersonScore(a.person().maker() ? a.person() : b.person(),
                                concat(a.seeds(), b.seeds()), a.weight() + b.weight()));
            }
        }

        void names(TitleDetails d) {
            d.keywords().forEach(k -> names.put("k:" + k.id(), k.name()));
            d.people().forEach(p -> names.put("p:" + p.id(), p.name()));
        }

        double norm() {
            return Math.sqrt(w.values().stream().mapToDouble(x -> x * x).sum());
        }

        double cosine(Map<String, Double> f) {
            double dot = 0;
            double fn = 0;
            for (Map.Entry<String, Double> e : f.entrySet()) {
                dot += e.getValue() * w.getOrDefault(e.getKey(), 0.0);
                fn += e.getValue() * e.getValue();
            }
            double n = norm();
            return n == 0 || fn == 0 ? 0 : dot / (n * Math.sqrt(fn));
        }

        /** The strongest features of a prefix ("k:", "g:", "l:"), best first. */
        List<Map.Entry<String, Double>> top(String prefix, int n) {
            return w.entrySet().stream().filter(e -> e.getKey().startsWith(prefix) && e.getValue() > 0)
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(n).toList();
        }

        double share(String prefix, String key) {
            double total = w.entrySet().stream().filter(e -> e.getKey().startsWith(prefix))
                    .mapToDouble(e -> Math.max(0, e.getValue())).sum();
            return total == 0 ? 0 : Math.max(0, w.getOrDefault(key, 0.0)) / total;
        }
    }

    private static List<String> concat(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>(a);
        b.stream().filter(x -> !out.contains(x)).forEach(out::add);
        return out;
    }

    // ---- candidates ----

    private static void add(Map<String, Pool> pool, Candidate c, Prov prov) {
        Pool p = pool.computeIfAbsent(c.key(), k -> new Pool(c));
        p.provs.add(prov);
        p.support += prov.strength();
    }

    private void gatherNeighbours(List<Known> seeds, Map<String, TitleDetails> details, Map<String, Pool> pool) {
        for (Known k : seeds.stream().limit(NEIGHBOUR_SEEDS).toList()) {
            TitleDetails d = details.get(k.key());
            if (d == null) {
                continue;
            }
            String name = k.title() != null ? k.title() : d.title().title();
            List<Candidate> recs = d.recommendations();
            for (int i = 0; i < recs.size(); i++) {
                add(pool, recs.get(i), new Prov("BECAUSE", k.key(), name, k.weight() * (1 - i / 30.0)));
            }
            List<Candidate> sim = d.similar();
            for (int i = 0; i < Math.min(sim.size(), 12); i++) {
                add(pool, sim.get(i), new Prov("BECAUSE", k.key(), name, 0.45 * k.weight() * (1 - i / 20.0)));
            }
        }
    }

    /** People in several of the user's titles: makers from 2, actors from 3. */
    static List<Profile.PersonScore> keyPeople(Profile taste) {
        return taste.people.values().stream()
                .filter(p -> p.seeds().size() >= (p.person().maker() ? 2 : 3))
                .sorted(Comparator.comparingDouble(Profile.PersonScore::weight).reversed())
                .limit(6).toList();
    }

    private void gatherPeople(Profile taste, Map<String, Pool> pool) {
        List<Profile.PersonScore> people = keyPeople(taste);
        List<CompletableFuture<List<Candidate>>> work = people.stream()
                .map(p -> CompletableFuture.supplyAsync(() -> tmdb.work(p.person()), pool(this.pool))).toList();
        for (int i = 0; i < people.size(); i++) {
            Profile.PersonScore p = people.get(i);
            for (Candidate c : work.get(i).join()) {
                add(pool, c, new Prov("PERSON", "p:" + p.person().id(), p.person().name(), 0.5 * Math.min(p.weight(), 6)));
            }
        }
    }

    private void gatherCollections(List<Known> seeds, Map<String, TitleDetails> details, Map<String, Pool> pool) {
        Map<Integer, TitleDetails.Feature> collections = new LinkedHashMap<>();
        Map<Integer, Double> weight = new HashMap<>();
        for (Known k : seeds) {
            TitleDetails d = details.get(k.key());
            if (d != null && d.collection() != null && k.lead() != Signal.Kind.LIBRARY) {
                collections.putIfAbsent(d.collection().id(), d.collection());
                weight.merge(d.collection().id(), k.weight(), Double::sum);
            }
        }
        collections.values().stream().limit(8).forEach(col -> {
            for (Candidate c : tmdb.collection(col.id())) {
                add(pool, c, new Prov("COLLECTION", "col:" + col.id(), col.name(), 1.2 * weight.get(col.id())));
            }
        });
    }

    /** Discover on the favourite keywords, best rated with enough votes. */
    private void gatherThemes(Profile taste, Map<String, Pool> pool) {
        List<Map.Entry<String, Double>> themes = taste.top("k:", 5);
        List<CompletableFuture<Void>> jobs = new ArrayList<>();
        for (Map.Entry<String, Double> t : themes) {
            String id = t.getKey().substring(2);
            String name = taste.names.getOrDefault(t.getKey(), id);
            for (ContentType type : ContentType.values()) {
                jobs.add(CompletableFuture.supplyAsync(() -> tmdb.discover(type, Map.of(
                        "with_keywords", id, "sort_by", "vote_average.desc",
                        "vote_count.gte", type == ContentType.TV ? "60" : "150")), pool(this.pool)).thenAccept(list -> {
                    synchronized (pool) {
                        list.forEach(c -> add(pool, c, new Prov("THEME", t.getKey(), name, 1.0)));
                    }
                }));
            }
        }
        jobs.forEach(CompletableFuture::join);
    }

    /** Acclaimed titles of the favourite genres in languages the user rarely watches, three a day. */
    private void gatherBubble(Profile taste, Map<String, Pool> pool, LocalDate today) {
        List<String> unfamiliar = WORLD.stream().filter(l -> taste.share("l:", "l:" + l) < 0.04).toList();
        if (unfamiliar.isEmpty()) {
            return;
        }
        List<Map.Entry<String, Double>> genres = taste.top("g:", 3);
        if (genres.isEmpty()) {
            return;
        }
        List<CompletableFuture<Void>> jobs = new ArrayList<>();
        int start = (int) (today.toEpochDay() % unfamiliar.size());
        for (int i = 0; i < Math.min(3, unfamiliar.size()); i++) {
            String lang = unfamiliar.get((start + i) % unfamiliar.size());
            String genre = genres.get(i % genres.size()).getKey().substring(2);
            for (ContentType type : ContentType.values()) {
                Integer g = Integer.parseInt(genre);
                // A genre id only exists on one side; use the twin on the other
                String gid = String.valueOf(validFor(type, g));
                jobs.add(CompletableFuture.supplyAsync(() -> tmdb.discover(type, Map.of(
                        "with_original_language", lang, "with_genres", gid, "sort_by", "vote_average.desc",
                        "vote_count.gte", type == ContentType.TV ? "80" : "200")), pool(this.pool)).thenAccept(list -> {
                    synchronized (pool) {
                        list.forEach(c -> add(pool, c, new Prov("BUBBLE", "l:" + lang, language(lang), 0.8)));
                    }
                }));
            }
        }
        jobs.forEach(CompletableFuture::join);
    }

    private static int validFor(ContentType type, int genre) {
        boolean tvOnly = genre >= 10759 && genre <= 10768;
        boolean movieOnly = Set.of(28, 12, 14, 878, 10752, 27, 36, 10402, 10749, 53, 10770).contains(genre);
        if (type == ContentType.TV && movieOnly || type == ContentType.MOVIE && tvOnly) {
            return GENRE_TWIN.getOrDefault(genre, 18); // no twin (horror, romance on TV): drama
        }
        return genre;
    }

    /** Films out in the next four months and shows that just started, in the favourite genres. */
    private void gatherSoon(Profile taste, Map<String, Pool> pool, LocalDate today) {
        List<Map.Entry<String, Double>> genres = taste.top("g:", 4);
        if (genres.isEmpty()) {
            return;
        }
        String movieGenres = genres.stream().map(e -> validFor(ContentType.MOVIE, Integer.parseInt(e.getKey().substring(2))))
                .distinct().map(String::valueOf).collect(Collectors.joining("|"));
        String tvGenres = genres.stream().map(e -> validFor(ContentType.TV, Integer.parseInt(e.getKey().substring(2))))
                .distinct().map(String::valueOf).collect(Collectors.joining("|"));
        String from = today.plusDays(1).toString();
        List<Candidate> films = tmdb.discover(ContentType.MOVIE, Map.of("with_genres", movieGenres,
                "primary_release_date.gte", from, "primary_release_date.lte", today.plusDays(120).toString(),
                "sort_by", "popularity.desc", "with_release_type", "2|3|4"));
        List<Candidate> shows = tmdb.discover(ContentType.TV, Map.of("with_genres", tvGenres,
                "first_air_date.gte", today.minusDays(45).toString(), "first_air_date.lte", today.plusDays(90).toString(),
                "sort_by", "popularity.desc"));
        films.forEach(c -> add(pool, c, new Prov("SOON", "soon", "Coming soon", 0.6)));
        shows.forEach(c -> add(pool, c, new Prov("SOON", "soon", "New show", 0.6)));
    }

    // ---- scoring ----

    private Map<String, TitleRating> ratings(List<Pool> refine) {
        try {
            return critics.apply(refine.stream().map(p -> p.c.key()).toList());
        } catch (RuntimeException e) {
            log.warn("Suggestions: no critics' scores this time: {}", e.getMessage());
            return Map.of();
        }
    }

    /** What critics think, 0..1: the Tomatometer and the Metascore (averaged when both), null when neither. */
    static Double critics(TitleRating r) {
        if (r == null || r.tomatometer() == null && r.metacritic() == null) {
            return null;
        }
        if (r.tomatometer() == null || r.metacritic() == null) {
            return (r.tomatometer() != null ? r.tomatometer() : r.metacritic()) / 100.0;
        }
        return (r.tomatometer() + r.metacritic()) / 200.0;
    }

    /** Acclaimed: a Tomatometer of 90+ (not contradicted by the Metascore) or a Metascore of 80+. */
    static boolean acclaimed(TitleRating r) {
        return r != null && (r.tomatometer() != null && r.tomatometer() >= 90 && (r.metacritic() == null || r.metacritic() >= 70)
                || r.metacritic() != null && r.metacritic() >= 80);
    }

    /**
     * Critics and audiences both found it weak: MDBList's combined score under 55, or critics under 40% with
     * no strong combined score to make up for it. Titles not out yet are never weak.
     */
    static boolean weak(Pool p, LocalDate today) {
        TitleRating r = p.rating;
        if (r == null || upcoming(p.title(), today)) {
            return false;
        }
        Double crit = critics(r);
        return r.score() != null && r.score() < 55 || crit != null && crit < 0.4 && (r.score() == null || r.score() < 65);
    }

    /** A rating with few votes pulled towards 6.5, mapped to 0..1 (5 → 0, 9 → 1). */
    static double quality(Candidate c) {
        double m = 150;
        double r = (c.voteCount() * c.voteAverage() + m * 6.5) / (c.voteCount() + m);
        return Math.max(0, Math.min(1, (r - 5) / 4));
    }

    /** 1 for a title few people know, 0 for a blockbuster (TMDB popularity is roughly logarithmic). */
    static double novelty(Candidate c) {
        return Math.max(0, Math.min(1, 1 - Math.log10(1 + c.popularity()) / Math.log10(400)));
    }

    /**
     * Little known (by this run's standards) yet excellent: critics 85+ when they reviewed it (and few IMDb
     * votes), otherwise a high TMDB rating from enough people.
     */
    boolean gem(Candidate c, TitleRating r) {
        if (c.popularity() > gemPopularity) {
            return false;
        }
        Double crit = critics(r);
        if (crit != null) {
            return crit >= 0.85 && (r.imdbVotes() == null || r.imdbVotes() <= 60_000);
        }
        return c.voteAverage() >= 7.3 && c.voteCount() >= 60 && c.voteCount() <= 1500;
    }

    boolean gem(Pool p) {
        return gem(p.title(), p.rating);
    }

    /**
     * Enough people rated it, and well enough: TMDB's lists also hold forgotten TV films and
     * duplicate entries. Titles not out yet have no ratings and pass.
     */
    static boolean worthIt(Pool p, LocalDate today) {
        Candidate c = p.c;
        if (upcoming(c, today) || p.provs.stream().allMatch(v -> v.kind().equals("SOON"))) {
            return true;
        }
        return c.voteCount() >= (c.type() == ContentType.TV ? 30 : 50) && c.voteAverage() >= 6.0;
    }

    static boolean upcoming(Candidate c, LocalDate today) {
        return c.releaseDate() != null && c.releaseDate().compareTo(today.toString()) > 0;
    }

    private void score(Pool p, Profile taste, Profile avoid, Map<String, Double> f, LocalDate today) {
        Candidate c = p.title();
        p.match = taste.cosine(f);
        p.negative = avoid.w.isEmpty() ? 0 : Math.max(0, avoid.cosine(f));
        double support = p.support / (p.support + 3);
        double angles = p.provs.stream().map(Prov::kind).distinct().count();
        double quality = upcoming(c, today) || c.voteCount() < 10 ? 0.5 : quality(c);
        if (p.rating != null && !upcoming(c, today)) {
            quality = blend(quality, p.rating);
        }
        p.score = 0.42 * p.match + 0.22 * support + 0.05 * (angles - 1) + 0.18 * quality + 0.14 * novelty(c)
                - 0.35 * p.negative;
    }

    /**
     * TMDB's quality (0..1) with MDBList's combined score (50 → 0, 90 → 1) and the critics' (40% → 0, 95% → 1)
     * when known: TMDB's own rating is easily pushed up by fans.
     */
    static double blend(double tmdbQuality, TitleRating r) {
        double q = tmdbQuality;
        if (r.score() != null) {
            q = 0.5 * q + 0.5 * clamp((r.score() - 50) / 40.0);
        }
        Double crit = critics(r);
        if (crit != null) {
            q = 0.7 * q + 0.3 * clamp((crit - 0.4) / 0.55);
        }
        return q;
    }

    private static double clamp(double x) {
        return Math.max(0, Math.min(1, x));
    }

    /** The best overall, plus enough of each angle that every row can still be filled. */
    private static List<Pool> pickToRefine(Collection<Pool> all) {
        List<Pool> sorted = all.stream().sorted(Comparator.comparingDouble((Pool p) -> p.score).reversed()).toList();
        Set<Pool> out = new java.util.LinkedHashSet<>(sorted.stream().limit(REFINE - 60).toList());
        for (String kind : List.of("PERSON", "COLLECTION", "THEME", "BUBBLE", "SOON")) {
            sorted.stream().filter(p -> p.has(kind)).limit(15).forEach(out::add);
        }
        return List.copyOf(out);
    }

    // ---- rows ----

    /** The order rows are shown in. */
    static final List<String> ORDER = List.of("TOP", "BECAUSE", "CRITICS", "PERSON", "THEME", "GEMS", "BUBBLE", "COLLECTION", "SOON");

    /**
     * Rows that need a particular kind of title (a person's work, a collection, another language)
     * pick first, so "Top picks" cannot take them all; the rest fill from what is left. Shown in
     * {@link #ORDER}.
     */
    private List<Suggestions.Row> rows(List<Pool> ranked, List<Known> seeds, Profile taste, LocalDate today) {
        Set<String> used = new HashSet<>();
        List<Suggestions.Row> rows = new ArrayList<>();
        List<Pool> current = ranked.stream().filter(p -> !upcoming(p.title(), today)).toList();

        for (Profile.PersonScore ps : keyPeople(taste).stream().limit(2).toList()) {
            String anchor = "p:" + ps.person().id();
            List<Pool> work = current.stream().filter(p -> p.provs.stream().anyMatch(v -> v.anchor().equals(anchor))
                    && p.match >= 0.1 && !used.contains(p.c.key())).toList();
            if (work.size() >= 4) {
                String role = switch (ps.person().role()) {
                    case "director" -> "Director";
                    case "creator" -> "Creator";
                    case "writer" -> "Writer";
                    default -> "In";
                };
                row(rows, used, "person-" + ps.person().id(), "PERSON", "More from " + ps.person().name(),
                        role + " of " + list(ps.seeds(), 2), diverse(work, used, 10, 0.1), p -> reason(p, taste, false));
            }
        }

        List<Pool> col = ranked.stream().filter(p -> p.has("COLLECTION") && !used.contains(p.c.key()))
                .sorted(Comparator.comparing((Pool p) -> p.title().releaseDate() == null ? "9" : p.title().releaseDate()))
                .toList();
        if (!col.isEmpty()) {
            row(rows, used, "collections", "COLLECTION", "Complete the collection", null, col.stream().limit(ROW).toList(),
                    p -> "Part of " + p.best("COLLECTION").orElseThrow().anchorName());
        }

        List<Pool> bubble = current.stream().filter(p -> p.has("BUBBLE") && !used.contains(p.c.key())).toList();
        if (bubble.size() >= 4) {
            List<Pool> picked = diverse(bubble, used, 10, 0.4);
            row(rows, used, "bubble", "BUBBLE", "Outside your bubble",
                    "Acclaimed " + list(picked.stream().map(p -> p.best("BUBBLE").orElseThrow().anchorName()).distinct().toList(), 3)
                            + " titles in genres you like",
                    picked, p -> language(p.title().originalLanguage()) + " · " + genreName(p.title()));
        }

        List<Pool> soon = ranked.stream().filter(p -> p.has("SOON") && upcoming(p.title(), today) || p.has("SOON") && p.match > 0.2)
                .filter(p -> !used.contains(p.c.key()))
                .sorted(Comparator.comparingDouble((Pool p) -> -p.score)).limit(10)
                .sorted(Comparator.comparing((Pool p) -> p.title().releaseDate() == null ? "9" : p.title().releaseDate()))
                .toList();
        if (soon.size() >= 3) {
            row(rows, used, "soon", "SOON", "Coming soon", "New and upcoming, in what you like", soon,
                    p -> soonReason(p.title(), today));
        }

        List<Pool> acclaimed = current.stream().filter(p -> acclaimed(p.rating) && p.match > 0.2 && !used.contains(p.c.key()))
                .toList();
        if (acclaimed.size() >= 4) {
            row(rows, used, "critics", "CRITICS", "Critics' picks", "Acclaimed by critics, in what you like",
                    diverse(acclaimed, used, 10, 0.3), p -> criticsReason(p.rating));
        }

        row(rows, used, "top", "TOP", "Top picks for you", "The best match for everything you watch and save",
                diverse(current, used, 12, 0.35), p -> reason(p, taste, true));

        int because = 0;
        double floor = percentile(current, 0.3);
        List<Known> order = new ArrayList<>(seeds.stream().filter(k -> k.lead() != Signal.Kind.LIBRARY).toList());
        seeds.stream().filter(k -> k.lead() == Signal.Kind.LIBRARY).forEach(order::add);
        for (Known k : order) {
            if (because >= 3 || because >= 2 && k.lead() == Signal.Kind.LIBRARY) {
                break;
            }
            List<Pool> from = current.stream().filter(p -> p.best("BECAUSE").map(b -> b.anchor().equals(k.key())).orElse(false)
                    && p.score >= floor && !used.contains(p.c.key())).toList();
            if (from.size() >= 4 && k.title() != null) {
                because++;
                row(rows, used, "because-" + k.key(), "BECAUSE", "Because you " + k.lead().verb + " " + k.title(), null,
                        diverse(from, used, ROW, 0.2), p -> reason(p, taste, false));
            }
        }

        for (Map.Entry<String, Double> theme : taste.top("k:", 3)) {
            if (rows.stream().filter(r -> r.kind().equals("THEME")).count() >= 2) {
                break;
            }
            String name = taste.names.get(theme.getKey());
            List<Pool> t = current.stream().filter(p -> p.provs.stream().anyMatch(v -> v.anchor().equals(theme.getKey()))
                    && !used.contains(p.c.key())).toList();
            if (name != null && t.size() >= 4) {
                row(rows, used, "theme-" + theme.getKey(), "THEME", "More “" + name + "”",
                        "A theme that runs through what you watch", diverse(t, used, ROW, 0.2), p -> reason(p, taste, false));
            }
        }

        List<Pool> gems = current.stream().filter(p -> gem(p) && p.match > 0.25 && !used.contains(p.c.key())).toList();
        if (gems.size() >= 4) {
            row(rows, used, "gems", "GEMS", "Hidden gems", "Loved by critics, little known, close to your taste",
                    diverse(gems, used, ROW, 0.3), SuggestionEngine::gemReason);
        }


        List<Suggestions.Row> ordered = new ArrayList<>(rows);
        ordered.sort(Comparator.comparingInt(r -> ORDER.indexOf(r.kind())));
        return ordered;
    }

    private void row(List<Suggestions.Row> rows, Set<String> used, String id, String kind, String title, String subtitle,
                     List<Pool> items, java.util.function.Function<Pool, String> reason) {
        if (items.isEmpty()) {
            return;
        }
        items.forEach(p -> used.add(p.c.key()));
        rows.add(new Suggestions.Row(id, kind, title, subtitle, items.stream().map(p -> item(p, reason.apply(p))).toList()));
    }

    /**
     * Picks {@code n} by score, each time lowering the ones that look like what was already picked
     * (same genres, same seed): variety over a wall of near-duplicates.
     */
    static List<Pool> diverse(List<Pool> ranked, Set<String> used, int n, double lambda) {
        List<Pool> left = ranked.stream().filter(p -> !used.contains(p.c.key())).limit(n * 4L).collect(Collectors.toList());
        List<Pool> out = new ArrayList<>();
        while (out.size() < n && !left.isEmpty()) {
            Pool best = null;
            double bestValue = Double.NEGATIVE_INFINITY;
            for (Pool p : left) {
                double sim = out.stream().mapToDouble(o -> similarity(o, p)).max().orElse(0);
                double v = p.score - lambda * sim;
                if (v > bestValue) {
                    bestValue = v;
                    best = p;
                }
            }
            out.add(best);
            left.remove(best);
        }
        return out;
    }

    private static double similarity(Pool a, Pool b) {
        Set<Integer> ga = new HashSet<>(a.title().genreIds());
        Set<Integer> gb = new HashSet<>(b.title().genreIds());
        Set<Integer> union = new HashSet<>(ga);
        union.addAll(gb);
        ga.retainAll(gb);
        double genres = union.isEmpty() ? 0 : ga.size() / (double) union.size();
        String sa = a.best("BECAUSE").map(Prov::anchor).orElse("a");
        String sb = b.best("BECAUSE").map(Prov::anchor).orElse("b");
        return 0.7 * genres + (sa.equals(sb) ? 0.3 : 0) + (a.c.type() == b.c.type() ? 0 : -0.1);
    }

    private Suggestions.Item item(Pool p, String reason) {
        Candidate c = p.title();
        List<String> tags = new ArrayList<>();
        tags.add(genreName(c));
        if (c.originalLanguage() != null && !c.originalLanguage().equals("en")) {
            tags.add(language(c.originalLanguage()));
        }
        if (gem(p)) {
            tags.add("Hidden gem");
        }
        return new Suggestions.Item(c.key(), c.type(), c.tmdbId(), c.title(),
                c.originalTitle() != null && !c.originalTitle().equals(c.title()) ? c.originalTitle() : null,
                c.year(), c.releaseDate(), c.overview(), c.posterUrl(), c.backdropUrl(),
                c.voteCount() >= 10 ? Math.round(c.voteAverage() * 10) / 10.0 : null, c.voteCount(), reason,
                tags.stream().filter(t -> t != null && !t.isBlank()).distinct().toList(),
                onVixSrc.test(c.type(), c.tmdbId()), false);
    }

    // ---- reasons ----

    /**
     * Why a title is here. On "Top picks" (where the row says nothing) the strongest angle; elsewhere
     * (the row already says "Because you watched X") what it shares with the user's taste.
     */
    private String reason(Pool p, Profile taste, boolean angle) {
        if (angle) {
            Optional<Prov> because = p.best("BECAUSE");
            Optional<Prov> person = p.best("PERSON");
            Optional<Prov> col = p.best("COLLECTION");
            if (col.isPresent()) {
                return "Part of " + col.get().anchorName();
            }
            if (person.isPresent() && (because.isEmpty() || person.get().strength() > because.get().strength())) {
                return "From " + person.get().anchorName();
            }
            if (because.isPresent()) {
                long others = p.provs.stream().filter(v -> v.kind().equals("BECAUSE")).map(Prov::anchor).distinct().count() - 1;
                return "Like " + because.get().anchorName() + (others > 0 ? " and " + others + " more you know" : "");
            }
        }
        List<String> shared = shared(p, taste);
        if (!shared.isEmpty()) {
            return capitalise(String.join(" · ", shared));
        }
        if (gem(p)) {
            return gemReason(p);
        }
        Candidate c = p.title();
        return c.voteCount() >= 10 ? String.format(Locale.ROOT, "%.1f★ · %s", c.voteAverage(), genreName(c)) : genreName(c);
    }

    private static double percentile(List<Pool> pools, double q) {
        double[] scores = pools.stream().mapToDouble(p -> p.score).sorted().toArray();
        return scores.length == 0 ? 0 : scores[(int) (scores.length * q)];
    }

    /** Up to two keywords or people this title shares with the strongest part of the taste profile. */
    private static List<String> shared(Pool p, Profile taste) {
        if (p.details == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        p.details.people().stream().filter(TitleDetails.Person::maker)
                .filter(x -> taste.w.getOrDefault("p:" + x.id(), 0.0) > 1.5).findFirst()
                .ifPresent(x -> out.add("from " + x.name()));
        p.details.keywords().stream()
                .sorted(Comparator.comparingDouble((TitleDetails.Feature k) -> -taste.w.getOrDefault("k:" + k.id(), 0.0)))
                .filter(k -> taste.w.getOrDefault("k:" + k.id(), 0.0) > 0.8)
                .limit(2 - out.size()).forEach(k -> out.add(k.name()));
        return out;
    }

    private static String gemReason(Pool p) {
        Candidate c = p.title();
        if (critics(p.rating) != null) {
            return "Hidden gem · " + criticsReason(p.rating);
        }
        return "Hidden gem · " + String.format(Locale.ROOT, "%.1f", c.voteAverage()) + "★ from " + votes(c.voteCount()) + " votes";
    }

    /** "Tomatometer 96% · Metascore 84". */
    static String criticsReason(TitleRating r) {
        List<String> out = new ArrayList<>();
        if (r.tomatometer() != null) {
            out.add("Tomatometer " + r.tomatometer() + "%");
        }
        if (r.metacritic() != null) {
            out.add("Metascore " + r.metacritic());
        }
        return String.join(" · ", out);
    }

    private static String soonReason(Candidate c, LocalDate today) {
        if (c.releaseDate() == null) {
            return "Coming soon";
        }
        LocalDate d = LocalDate.parse(c.releaseDate());
        String date = d.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH));
        if (!d.isAfter(today)) {
            return "New show · started " + date;
        }
        return (c.type() == ContentType.TV ? "Starts " : "Out ") + date;
    }

    private static String votes(int n) {
        return n >= 1000 ? String.format(Locale.ROOT, "%.1fk", n / 1000.0) : String.valueOf(n);
    }

    static String genreName(Candidate c) {
        return c.genreIds().stream().map(GENRES::get).filter(g -> g != null).findFirst()
                .orElse(c.type() == ContentType.TV ? "Show" : "Film");
    }

    static String language(String code) {
        if (code == null) {
            return "";
        }
        String name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH);
        return name.isBlank() ? code : name;
    }

    private static String list(List<String> names, int max) {
        List<String> n = names.stream().limit(max).toList();
        return n.size() <= 1 ? String.join("", n) : String.join(", ", n.subList(0, n.size() - 1)) + " and " + n.get(n.size() - 1);
    }

    private static String capitalise(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // ---- fetching ----

    private static Executor pool(Executor e) {
        return e;
    }

    private Map<String, TitleDetails> fetch(List<Object[]> titles) {
        List<CompletableFuture<Optional<TitleDetails>>> jobs = titles.stream()
                .map(t -> CompletableFuture.supplyAsync(() -> tmdb.details((ContentType) t[0], (Integer) t[1]), pool))
                .toList();
        Map<String, TitleDetails> out = new HashMap<>();
        for (CompletableFuture<Optional<TitleDetails>> j : jobs) {
            j.join().ifPresent(d -> out.put(d.title().key(), d));
        }
        return out;
    }
}
