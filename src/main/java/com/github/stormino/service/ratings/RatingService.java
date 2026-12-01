package com.github.stormino.service.ratings;

import com.github.stormino.config.AppProperties;
import com.github.stormino.model.DownloadTask.ContentType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Scores (Rotten Tomatoes, IMDb, Metacritic, Letterboxd, MDBList) for any TMDB title. Answers are kept in SQLite:
 * the UI gets what is kept at once, and titles never asked are looked up on MDBList in the background, up to 200
 * per request, within a daily budget of requests.
 */
@Slf4j
@Service
public class RatingService {

    /** What the UI gets for the titles it shows. */
    @Schema(name = "Ratings")
    public record View(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "MDBLIST_API_KEY is set")
            boolean available,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Scores by title key (\"MOVIE:603\"); titles without a score are left out")
            Map<String, TitleRating> ratings,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Titles being looked up now: ask again in a few seconds")
            List<String> pending) {
    }

    /** At most this many titles per request. */
    static final int MAX_KEYS = 200;
    /** Titles waiting for a lookup at most; more are asked for again when shown again. */
    static final int MAX_QUEUE = 1000;
    /** Scores are asked again after a month (they move a little), "no score" after a week. */
    static final Duration KEEP = Duration.ofDays(30);
    static final Duration KEEP_NONE = Duration.ofDays(7);
    private static final long PACE_MS = 1000;

    private final MdbListClient client;
    private final RatingStore store;
    private final boolean available;
    private final int dailyLimit;
    private final Clock clock;
    private final Executor executor;
    private final long paceMs;

    private final Set<TitleKey> queue = new LinkedHashSet<>();
    private final AtomicBoolean draining = new AtomicBoolean();
    private LocalDate day;
    private int usedToday;
    /** What MDBList said was left today, after the last request. */
    private Integer remoteLeft;
    private LocalDateTime pausedUntil = LocalDateTime.MIN;

    @Autowired
    public RatingService(JdbcClient jdbc, ObjectMapper json, AppProperties properties) {
        this(new MdbListClient(new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(15)).build(), json,
                        HttpUrl.get("https://api.mdblist.com/"), properties.getRatings().getApiKey()),
                new RatingStore(jdbc), properties.getRatings().isConfigured(), properties.getRatings().getDailyLimit(),
                Clock.systemDefaultZone(), Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "ratings");
                    t.setDaemon(true);
                    return t;
                }), PACE_MS);
    }

    RatingService(MdbListClient client, RatingStore store, boolean available, int dailyLimit, Clock clock,
                  Executor executor, long paceMs) {
        this.client = client;
        this.store = store;
        this.available = available;
        this.dailyLimit = dailyLimit;
        this.clock = clock;
        this.executor = executor;
        this.paceMs = paceMs;
    }

    public View lookup(List<String> titles) {
        if (!available) {
            return new View(false, Map.of(), List.of());
        }
        List<TitleKey> keys = titles.stream().map(TitleKey::parse).flatMap(Optional::stream).distinct().limit(MAX_KEYS).toList();
        Map<String, RatingStore.Kept> kept = store.find(keys);
        LocalDateTime now = LocalDateTime.now(clock);
        Map<String, TitleRating> ratings = new LinkedHashMap<>();
        List<TitleKey> ask = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        for (TitleKey k : keys) {
            RatingStore.Kept c = kept.get(k.toString());
            if (c != null && !c.rating().empty()) {
                ratings.put(k.toString(), c.rating());
            }
            if (c == null || c.at().plus(c.rating().empty() ? KEEP_NONE : KEEP).isBefore(now)) {
                ask.add(k);
                if (c == null) {
                    pending.add(k.toString());
                }
            }
        }
        if (!ask.isEmpty() && enqueue(ask, now)) {
            drainLater();
            return new View(true, ratings, pending);
        }
        return new View(true, ratings, List.of());
    }

    /**
     * For the suggestions run (a background thread that can wait): the scores of these titles, after asking
     * MDBList right away for the ones never asked or old, within today's budget. Titles without any score are
     * left out.
     */
    public Map<String, TitleRating> scoresNow(Collection<String> titles) {
        if (!available) {
            return Map.of();
        }
        List<TitleKey> keys = titles.stream().map(TitleKey::parse).flatMap(Optional::stream).distinct().toList();
        LocalDateTime now = LocalDateTime.now(clock);
        Map<String, RatingStore.Kept> kept = store.find(keys);
        Map<ContentType, List<TitleKey>> ask = new LinkedHashMap<>();
        for (TitleKey k : keys) {
            RatingStore.Kept c = kept.get(k.toString());
            if (c == null || c.at().plus(c.rating().empty() ? KEEP_NONE : KEEP).isBefore(now)) {
                ask.computeIfAbsent(k.type(), t -> new ArrayList<>()).add(k);
            }
        }
        boolean asked = false;
        for (List<TitleKey> ofType : ask.values()) {
            for (int i = 0; i < ofType.size(); i += MdbListClient.MAX_BATCH) {
                if (!reserve()) {
                    break;
                }
                ask(ofType.subList(i, Math.min(ofType.size(), i + MdbListClient.MAX_BATCH)));
                asked = true;
            }
        }
        if (asked) {
            kept = store.find(keys);
        }
        Map<String, TitleRating> out = new LinkedHashMap<>();
        kept.forEach((k, v) -> {
            if (!v.rating().empty()) {
                out.put(k, v.rating());
            }
        });
        return out;
    }

    /** One request off today's budget, false when there is none left or MDBList said stop. */
    private synchronized boolean reserve() {
        LocalDateTime now = LocalDateTime.now(clock);
        if (now.isBefore(pausedUntil) || budgetLeft(now) <= 0) {
            return false;
        }
        usedToday++;
        return true;
    }

    /** False when nothing can be asked now (budget used, MDBList said stop). */
    private synchronized boolean enqueue(List<TitleKey> keys, LocalDateTime now) {
        if (now.isBefore(pausedUntil) || budgetLeft(now) <= 0) {
            return false;
        }
        for (TitleKey k : keys) {
            if (queue.size() >= MAX_QUEUE) {
                break;
            }
            queue.add(k);
        }
        return true;
    }

    private int budgetLeft(LocalDateTime now) {
        if (!now.toLocalDate().equals(day)) {
            day = now.toLocalDate();
            usedToday = 0;
            remoteLeft = null;
        }
        return remoteLeft == null ? dailyLimit - usedToday : Math.min(dailyLimit - usedToday, remoteLeft);
    }

    private void drainLater() {
        if (draining.compareAndSet(false, true)) {
            executor.execute(this::drain);
        }
    }

    private void drain() {
        try {
            List<TitleKey> next;
            while ((next = take()) != null) {
                ask(next);
                if (paceMs > 0) {
                    Thread.sleep(paceMs);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            draining.set(false);
            synchronized (this) {
                // Something was queued just as the loop ended
                if (!queue.isEmpty() && !Thread.currentThread().isInterrupted()) {
                    drainLater();
                }
            }
        }
    }

    /** The next titles to ask (one type, one request), counted against today's budget; null when done. */
    private synchronized List<TitleKey> take() {
        LocalDateTime now = LocalDateTime.now(clock);
        if (queue.isEmpty() || now.isBefore(pausedUntil)) {
            return null;
        }
        if (budgetLeft(now) <= 0) {
            log.info("Ratings: no MDBList requests left today, {} titles wait until tomorrow", queue.size());
            queue.clear();
            return null;
        }
        List<TitleKey> batch = new ArrayList<>();
        Iterator<TitleKey> it = queue.iterator();
        ContentType type = null;
        while (it.hasNext() && batch.size() < MdbListClient.MAX_BATCH) {
            TitleKey k = it.next();
            if (type == null || k.type() == type) {
                type = k.type();
                batch.add(k);
                it.remove();
            }
        }
        usedToday++;
        return batch;
    }

    private void ask(List<TitleKey> batch) {
        try {
            ContentType type = batch.getFirst().type();
            MdbListClient.Batch answer = client.fetch(type, batch.stream().map(TitleKey::tmdbId).toList());
            synchronized (this) {
                if (answer.remaining() != null) {
                    remoteLeft = answer.remaining();
                }
            }
            LocalDateTime at = LocalDateTime.now(clock);
            for (TitleKey k : batch) {
                store.save(k, answer.found().getOrDefault(k.tmdbId(), TitleRating.NONE), at);
            }
        } catch (MdbListClient.Refused e) {
            LocalDateTime now = LocalDateTime.now(clock);
            synchronized (this) {
                pausedUntil = e.status == 429 ? now.toLocalDate().plusDays(1).atStartOfDay() : now.plusHours(6);
                queue.clear();
            }
            log.warn("Ratings: {}; no more lookups until {}", e.getMessage(), pausedUntil);
        } catch (IOException | RuntimeException e) {
            log.warn("Ratings: could not look up {} titles: {}", batch.size(), e.getMessage());
        }
    }

    @PreDestroy
    void stop() {
        if (executor instanceof ExecutorService s) {
            s.shutdownNow();
        }
    }
}
