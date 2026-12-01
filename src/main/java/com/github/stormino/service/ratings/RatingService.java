package com.github.stormino.service.ratings;

import com.github.stormino.config.AppProperties;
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
 * Rotten Tomatoes scores for any TMDB title. Answers are kept in SQLite: the UI gets what is kept at
 * once, and titles never asked are looked up on MDBList in the background, within a daily budget.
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
    private static final long PACE_MS = 150;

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
        }
        return dailyLimit - usedToday;
    }

    private void drainLater() {
        if (draining.compareAndSet(false, true)) {
            executor.execute(this::drain);
        }
    }

    private void drain() {
        try {
            TitleKey next;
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

    /** The next title to ask, counted against today's budget; null when done or out of budget. */
    private synchronized TitleKey take() {
        LocalDateTime now = LocalDateTime.now(clock);
        if (queue.isEmpty() || now.isBefore(pausedUntil)) {
            return null;
        }
        if (budgetLeft(now) <= 0) {
            log.info("Ratings: {} lookups used today, the other {} titles wait until tomorrow", usedToday, queue.size());
            queue.clear();
            return null;
        }
        Iterator<TitleKey> it = queue.iterator();
        TitleKey k = it.next();
        it.remove();
        usedToday++;
        return k;
    }

    private void ask(TitleKey k) {
        try {
            store.save(k, client.fetch(k.type(), k.tmdbId()), LocalDateTime.now(clock));
        } catch (MdbListClient.Refused e) {
            LocalDateTime now = LocalDateTime.now(clock);
            synchronized (this) {
                pausedUntil = e.status == 429 ? now.toLocalDate().plusDays(1).atStartOfDay() : now.plusHours(6);
                queue.clear();
            }
            log.warn("Ratings: {}; no more lookups until {}", e.getMessage(), pausedUntil);
        } catch (IOException | RuntimeException e) {
            log.warn("Ratings: could not look up {}: {}", k, e.getMessage());
        }
    }

    @PreDestroy
    void stop() {
        if (executor instanceof ExecutorService s) {
            s.shutdownNow();
        }
    }
}
