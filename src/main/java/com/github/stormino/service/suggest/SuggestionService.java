package com.github.stormino.service.suggest;

import com.github.stormino.config.AppProperties;
import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.service.MonitoringService;
import com.github.stormino.service.TmdbMetadataService;
import com.github.stormino.service.VixSrcAvailabilityService;
import com.github.stormino.service.ratings.RatingService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The "For you" tab: gathers a user's signals (Jellyfin, watchlist, opened titles, feedback, the
 * household library), runs the {@link SuggestionEngine} in the background and keeps the result, so
 * the tab opens instantly. Feedback edits the kept result at once and counts from the next run.
 */
@Slf4j
@Service
public class SuggestionService {

    /** What the tab gets: the suggestions (maybe from an earlier run) and whether a run is going. */
    @io.swagger.v3.oas.annotations.media.Schema(name = "SuggestionsView")
    public record View(
            @io.swagger.v3.oas.annotations.media.Schema(requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED)
            Status status,
            @io.swagger.v3.oas.annotations.media.Schema(description = "Null until the first run is done")
            Suggestions suggestions,
            @io.swagger.v3.oas.annotations.media.Schema(requiredMode = io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED,
                    description = "Jellyfin is connected (JELLYFIN_URL, JELLYFIN_API_KEY)")
            boolean jellyfin,
            String message) {
    }

    @io.swagger.v3.oas.annotations.media.Schema(name = "SuggestionsStatus")
    public enum Status { READY, COMPUTING, EMPTY, UNAVAILABLE }

    private static final Pattern FOLDER = Pattern.compile("^(.*?)[ ._(\\[-]+((?:19|20)\\d{2})[)\\]]?$");

    private final SuggestionStore store;
    private final TmdbCatalog tmdb;
    private final JellyfinClient jellyfin;
    private final VixSrcAvailabilityService vixsrc;
    private final TmdbMetadataService metadata;
    private final MonitoringService monitoring;
    private final RatingService ratings;
    private final ExecutorService fetchPool = Executors.newFixedThreadPool(6, daemon("suggest-fetch"));
    private final ExecutorService runner = Executors.newSingleThreadExecutor(daemon("suggest"));
    private final Map<String, CompletableFuture<Suggestions>> running = new ConcurrentHashMap<>();
    private final Map<String, Optional<Integer>> folderIds = new ConcurrentHashMap<>();
    private final Map<String, String> lastError = new ConcurrentHashMap<>();

    public SuggestionService(JdbcClient jdbc, ObjectMapper json, AppProperties properties,
                             VixSrcAvailabilityService vixsrc, TmdbMetadataService metadata, MonitoringService monitoring,
                             RatingService ratings) {
        OkHttpClient http = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(30)).build();
        this.store = new SuggestionStore(jdbc, json);
        this.tmdb = new TmdbCatalog(http, json, properties);
        this.jellyfin = new JellyfinClient(http, json, properties.getJellyfin());
        this.vixsrc = vixsrc;
        this.metadata = metadata;
        this.monitoring = monitoring;
        this.ratings = ratings;
    }

    public View view(String user) {
        if (!tmdb.available()) {
            return new View(Status.UNAVAILABLE, null, jellyfin.enabled(),
                    "Suggestions need TMDB: set TMDB_API_KEY");
        }
        Optional<Suggestions> saved = store.snapshot(user);
        if (running.containsKey(user)) {
            return new View(Status.COMPUTING, saved.orElse(null), jellyfin.enabled(), null);
        }
        if (saved.isEmpty() || stale(saved.get())) {
            start(user);
            return new View(Status.COMPUTING, saved.orElse(null), jellyfin.enabled(), null);
        }
        Suggestions s = saved.get();
        return new View(s.rows().isEmpty() ? Status.EMPTY : Status.READY, s, jellyfin.enabled(), lastError.get(user));
    }

    /** Older than two days: the nightly run must have missed it (disabled, or HoS was down). */
    private static boolean stale(Suggestions s) {
        return s.computedAt().isBefore(Instant.now().minus(Duration.ofDays(2)));
    }

    public View refresh(String user) {
        if (tmdb.available()) {
            start(user);
        }
        return view(user);
    }

    /** Runs a user's suggestions in the background; one run per user at a time. */
    CompletableFuture<Suggestions> start(String user) {
        return running.computeIfAbsent(user, u -> CompletableFuture.supplyAsync(() -> compute(u), runner)
                .whenComplete((s, e) -> {
                    running.remove(u);
                    if (e != null) {
                        log.error("Suggestions for {} failed: {}", u, e.getMessage(), e);
                        lastError.put(u, "The last refresh failed: " + e.getMessage());
                    } else {
                        lastError.remove(u);
                    }
                }));
    }

    /** The nightly run: every user, one after the other. */
    public void refreshAll() {
        if (!tmdb.available()) {
            return;
        }
        for (String user : store.users()) {
            try {
                start(user).join();
            } catch (RuntimeException e) {
                // logged by start
            }
        }
    }

    Suggestions compute(String user) {
        long t0 = System.nanoTime();
        List<Signal> signals = signals(user);
        Set<Integer> films = vixsrc.catalogue(false);
        Set<Integer> shows = vixsrc.catalogue(true);
        SuggestionEngine engine = new SuggestionEngine(tmdb,
                (type, id) -> (type == ContentType.TV ? shows : films).contains(id), fetchPool, ratings::scoresNow);
        Suggestions s = engine.compute(signals, Instant.now(), LocalDate.now());
        store.saveSnapshot(user, s);
        log.info("Suggestions for {}: {} signals, {} rows in {} s", user, signals.size(), s.rows().size(),
                (System.nanoTime() - t0) / 1_000_000_000);
        return s;
    }

    /** Everything that says something about the user's taste. */
    List<Signal> signals(String user) {
        List<Signal> out = new ArrayList<>();
        for (JellyfinClient.Item i : jellyfin.library(user)) {
            if (i.favourite()) {
                out.add(new Signal(i.type(), i.tmdbId(), i.title(), Signal.Kind.FAVOURITE, 1, i.lastPlayed()));
            }
            if (i.watched() > 0) {
                out.add(new Signal(i.type(), i.tmdbId(), i.title(), Signal.Kind.WATCHED, i.watched(), i.lastPlayed()));
            } else if (!i.favourite()) {
                out.add(new Signal(i.type(), i.tmdbId(), i.title(), Signal.Kind.LIBRARY, 1, null));
            }
        }
        out.addAll(store.watchlist(user));
        out.addAll(store.opened(user));
        for (SuggestionStore.Feedback f : store.feedback(user)) {
            Signal.Kind kind = switch (f.verdict()) {
                case LIKE -> Signal.Kind.LIKED;
                case DISLIKE -> Signal.Kind.DISLIKED;
                case DISMISS -> Signal.Kind.DISMISSED;
                case SEEN -> Signal.Kind.SEEN;
            };
            out.add(new Signal(f.type(), f.tmdbId(), f.title(), kind, 1, f.at()));
        }
        // What HoS itself knows of the library, for titles Jellyfin did not already give
        Set<String> have = new HashSet<>();
        out.forEach(s -> have.add(s.key()));
        List<Signal> household = new ArrayList<>(store.household());
        if (!jellyfin.enabled()) {
            household.addAll(libraryFolders());
        }
        household.stream().filter(s -> have.add(s.key())).forEach(out::add);
        return out;
    }

    /** TV show folders that are not monitored, matched to TMDB by name and year (remembered). */
    private List<Signal> libraryFolders() {
        List<Signal> out = new ArrayList<>();
        try {
            for (MonitoringService.LibraryEntry e : monitoring.scanLibrary()) {
                if (e.monitoredShow() != null || e.directoryName() == null) {
                    continue;
                }
                Matcher m = FOLDER.matcher(e.directoryName());
                String name = (m.matches() ? m.group(1) : e.directoryName()).replace('.', ' ').strip();
                Integer year = m.matches() ? Integer.valueOf(m.group(2)) : null;
                folderIds.computeIfAbsent(e.directoryName(), d -> metadata.findTvShowId(name, year))
                        .ifPresent(id -> out.add(new Signal(ContentType.TV, id, name, Signal.Kind.LIBRARY, 1, null)));
            }
        } catch (RuntimeException e) {
            log.warn("Suggestions: cannot read the library folders: {}", e.getMessage());
        }
        return out;
    }

    // ---- activity and feedback ----

    public void recordSearch(String user, String query) {
        if (query != null && !query.isBlank()) {
            store.recordSearch(user, query.strip());
        }
    }

    /** Titles the user turned down (less like this, not interested, seen it), by key. */
    public Set<String> hidden(String user) {
        Set<String> out = new HashSet<>();
        store.feedback(user).stream().filter(f -> f.verdict() != SuggestionStore.Verdict.LIKE)
                .forEach(f -> out.add(Candidate.key(f.type(), f.tmdbId())));
        return out;
    }

    public void recordOpen(String user, ContentType type, int tmdbId, String title) {
        store.recordOpen(user, type, tmdbId, title);
    }

    /**
     * "More like this" marks the title; "less like this", "not interested" and "seen it" take it off the tab at once.
     * All three count from the next run.
     */
    public View feedback(String user, ContentType type, int tmdbId, SuggestionStore.Verdict verdict, String title) {
        store.feedback(user, type, tmdbId, verdict, title);
        store.snapshot(user).ifPresent(s -> store.saveSnapshot(user, edit(s, Candidate.key(type, tmdbId), verdict)));
        return view(user);
    }

    public View undo(String user, ContentType type, int tmdbId) {
        store.undo(user, type, tmdbId);
        store.snapshot(user).ifPresent(s -> store.saveSnapshot(user, edit(s, Candidate.key(type, tmdbId), null)));
        return view(user);
    }

    /** The kept suggestions after a verdict (null: undo a "more like this"). */
    static Suggestions edit(Suggestions s, String key, SuggestionStore.Verdict verdict) {
        List<Suggestions.Row> rows = new ArrayList<>();
        for (Suggestions.Row r : s.rows()) {
            List<Suggestions.Item> items = r.items().stream()
                    .filter(i -> !i.titleKey().equals(key) || verdict == null || verdict == SuggestionStore.Verdict.LIKE)
                    .map(i -> i.titleKey().equals(key) ? i.withLiked(verdict == SuggestionStore.Verdict.LIKE) : i)
                    .toList();
            if (!items.isEmpty()) {
                rows.add(new Suggestions.Row(r.id(), r.kind(), r.title(), r.subtitle(), items));
            }
        }
        return new Suggestions(s.computedAt(), s.basedOn(), rows);
    }

    @PreDestroy
    void stop() {
        runner.shutdownNow();
        fetchPool.shutdownNow();
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }
}
