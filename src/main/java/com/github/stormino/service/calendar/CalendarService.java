package com.github.stormino.service.calendar;

import com.github.stormino.api.dto.WatchlistItemDto;
import com.github.stormino.config.AppProperties;
import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.model.MonitoredShow;
import com.github.stormino.service.MonitoringService;
import com.github.stormino.service.WatchlistService;
import com.github.stormino.service.suggest.TmdbCatalog;
import com.github.stormino.util.ShowDirectoryScanner;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The Calendar tab: episodes of the monitored shows and of the shows on the user's watchlist (TVmaze, with TMDB's
 * next/last episode when TVmaze does not know the show), and when the watchlist's films come out.
 */
@Slf4j
@Service
public class CalendarService {

    @Schema(name = "Calendar")
    public record View(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate from,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate to,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<CalendarEntry> entries) {
    }

    static final int PAST_DAYS = 7;
    static final int FUTURE_DAYS = 90;
    static final Duration KEEP_EPISODES = Duration.ofHours(6);
    static final Duration KEEP_MISSING = Duration.ofDays(1);

    private final TmdbCatalog tmdb;
    private final TvMazeClient tvmaze;
    private final Supplier<List<MonitoredShow>> monitored;
    private final Function<String, List<WatchlistItemDto>> watchlist;
    private final String tvShowsPath;
    private final Clock clock;
    /** IMDb (or TheTVDB) id → TVmaze's id (empty: TVmaze does not know it), with when it was looked up. */
    private final Map<String, Kept<Optional<Integer>>> tvmazeIds = new ConcurrentHashMap<>();
    private final Map<Integer, Kept<List<TvMazeClient.Episode>>> episodes = new ConcurrentHashMap<>();

    private record Kept<T>(T value, Instant at) {
    }

    @Autowired
    public CalendarService(AppProperties properties, ObjectMapper json, MonitoringService monitoring, WatchlistService watchlist) {
        this(new TmdbCatalog(new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(20)).build(), json, properties),
                new TvMazeClient(new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(20)).build(), json,
                        HttpUrl.get("https://api.tvmaze.com/"), 2500),
                monitoring::listAll, watchlist::list, properties.getDownload().getTvShowsPath(), Clock.systemDefaultZone());
    }

    CalendarService(TmdbCatalog tmdb, TvMazeClient tvmaze, Supplier<List<MonitoredShow>> monitored,
                    Function<String, List<WatchlistItemDto>> watchlist, String tvShowsPath, Clock clock) {
        this.tmdb = tmdb;
        this.tvmaze = tvmaze;
        this.monitored = monitored;
        this.watchlist = watchlist;
        this.tvShowsPath = tvShowsPath;
        this.clock = clock;
    }

    /** A show in the calendar and why. */
    private record Show(int tmdbId, String title, String posterUrl, MonitoredShow monitored, boolean onWatchlist) {
    }

    public View calendar(String user) {
        LocalDate today = LocalDate.now(clock);
        LocalDate from = today.minusDays(PAST_DAYS);
        LocalDate to = today.plusDays(FUTURE_DAYS);
        if (!tmdb.available()) {
            return new View(from, to, List.of());
        }
        List<WatchlistItemDto> saved = watchlist.apply(user);
        Map<Integer, Show> shows = new LinkedHashMap<>();
        for (MonitoredShow m : monitored.get()) {
            if (m.isEnabled() && m.getTmdbId() != null) {
                shows.put(m.getTmdbId(), new Show(m.getTmdbId(), m.getTitle(), null, m, false));
            }
        }
        for (WatchlistItemDto w : saved) {
            if (w.contentType() == ContentType.TV && w.tmdbId() != null) {
                Show s = shows.get(w.tmdbId());
                shows.put(w.tmdbId(), new Show(w.tmdbId(), s != null ? s.title() : w.title(), w.posterUrl(),
                        s != null ? s.monitored() : null, true));
            }
        }

        List<CalendarEntry> out = new ArrayList<>();
        for (Show s : shows.values()) {
            try {
                out.addAll(episodes(s, from, to));
            } catch (RuntimeException e) {
                log.warn("Calendar: no episodes for {}: {}", s.title(), e.getMessage());
            }
        }
        for (WatchlistItemDto w : saved) {
            if (w.contentType() == ContentType.MOVIE && w.tmdbId() != null) {
                out.addAll(films(w, from, to));
            }
        }
        out.sort(Comparator.comparing(CalendarEntry::date)
                .thenComparing(e -> e.airsAt() != null ? e.airsAt() : Instant.MAX)
                .thenComparing(CalendarEntry::title)
                .thenComparing(e -> e.season() != null ? e.season() : 0)
                .thenComparing(e -> e.episode() != null ? e.episode() : 0));
        return new View(from, to, out);
    }

    private List<CalendarEntry> episodes(Show s, LocalDate from, LocalDate to) {
        Optional<TmdbCatalog.TvInfo> info = tmdb.tvInfo(s.tmdbId());
        String title = info.map(TmdbCatalog.TvInfo::name).filter(n -> !n.isBlank()).orElse(s.title());
        String poster = info.map(TmdbCatalog.TvInfo::posterUrl).orElse(s.posterUrl());
        ShowDirectoryScanner.Scan onDisk = s.monitored() != null
                ? ShowDirectoryScanner.scan(Path.of(tvShowsPath).resolve(s.monitored().getDirectoryName()))
                : ShowDirectoryScanner.Scan.EMPTY;

        List<TvMazeClient.Episode> all = info.flatMap(this::tvmazeEpisodes)
                .orElseGet(() -> info.map(i -> i.episodes().stream()
                        .map(e -> new TvMazeClient.Episode(e.season(), e.episode(), e.name(), e.airDate(), null)).toList())
                        .orElse(List.of()));
        Map<Integer, Integer> lastOfSeason = new LinkedHashMap<>();
        for (TvMazeClient.Episode e : all) {
            lastOfSeason.merge(e.season(), e.number(), Math::max);
        }
        List<CalendarEntry> out = new ArrayList<>();
        for (TvMazeClient.Episode e : all) {
            LocalDate day = e.airstamp() != null ? LocalDate.ofInstant(e.airstamp(), clock.getZone()) : e.airDate();
            if (day == null || day.isBefore(from) || day.isAfter(to)) {
                continue;
            }
            String note = e.number() == 1 ? (e.season() == 1 ? "Series premiere" : "Season premiere")
                    : e.number() == lastOfSeason.get(e.season()) && all.size() > 1 ? "Season finale" : null;
            out.add(new CalendarEntry(day, e.airstamp(), "EPISODE", ContentType.TV + ":" + s.tmdbId(), ContentType.TV,
                    s.tmdbId(), title, e.season(), e.number(), e.name(), poster, note, s.monitored() != null,
                    s.onWatchlist(), onDisk.contains(e.season(), e.number())));
        }
        return out;
    }

    /** TVmaze's episodes of the show, empty when TVmaze does not know it (or cannot be reached). */
    private Optional<List<TvMazeClient.Episode>> tvmazeEpisodes(TmdbCatalog.TvInfo info) {
        Instant now = clock.instant();
        try {
            Optional<Integer> id = tvmazeId(info, now);
            if (id.isEmpty()) {
                return Optional.empty();
            }
            Kept<List<TvMazeClient.Episode>> k = episodes.get(id.get());
            if (k != null && k.at().plus(KEEP_EPISODES).isAfter(now)) {
                return Optional.of(k.value());
            }
            List<TvMazeClient.Episode> eps = tvmaze.episodes(id.get());
            episodes.put(id.get(), new Kept<>(eps, now));
            return Optional.of(eps);
        } catch (IOException e) {
            log.debug("Calendar: TVmaze failed for {}: {}", info.name(), e.getMessage());
            return Optional.empty();
        }
    }

    private Optional<Integer> tvmazeId(TmdbCatalog.TvInfo info, Instant now) throws IOException {
        String key = info.imdbId() != null ? info.imdbId() : "tvdb" + info.tvdbId();
        Kept<Optional<Integer>> k = tvmazeIds.get(key);
        if (k != null && (k.value().isPresent() || k.at().plus(KEEP_MISSING).isAfter(now))) {
            return k.value();
        }
        Optional<Integer> id = info.imdbId() == null && info.tvdbId() == null ? Optional.empty()
                : tvmaze.lookup(info.imdbId(), info.tvdbId());
        tvmazeIds.put(key, new Kept<>(id, now));
        return id;
    }

    private List<CalendarEntry> films(WatchlistItemDto w, LocalDate from, LocalDate to) {
        Optional<TmdbCatalog.Releases> r = tmdb.releases(w.tmdbId());
        if (r.isEmpty()) {
            return List.of();
        }
        String title = r.get().title().isBlank() ? w.title() : r.get().title();
        String poster = r.get().posterUrl() != null ? r.get().posterUrl() : w.posterUrl();
        List<CalendarEntry> out = new ArrayList<>();
        if (r.get().cinema() != null && !r.get().cinema().isBefore(from) && !r.get().cinema().isAfter(to)) {
            out.add(new CalendarEntry(r.get().cinema(), null, "CINEMA", w.titleKey(), ContentType.MOVIE, w.tmdbId(), title,
                    null, null, null, poster, null, false, true, false));
        }
        if (r.get().digital() != null && !r.get().digital().isBefore(from) && !r.get().digital().isAfter(to)) {
            out.add(new CalendarEntry(r.get().digital(), null, "DIGITAL", w.titleKey(), ContentType.MOVIE, w.tmdbId(), title,
                    null, null, null, poster, null, false, true, false));
        }
        return out;
    }

    /** Keeps the monitored shows' episodes fresh, so the tab opens fast. */
    @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT6H")
    public void warmUp() {
        try {
            calendar("default");
        } catch (RuntimeException e) {
            log.debug("Calendar warm-up failed: {}", e.getMessage());
        }
    }
}
