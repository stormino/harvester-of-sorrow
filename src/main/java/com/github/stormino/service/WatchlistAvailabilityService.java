package com.github.stormino.service;

import com.github.stormino.model.ContentMetadata;
import com.github.stormino.model.ContentTypeFilter;
import com.github.stormino.model.DownloadTask;
import com.github.stormino.model.MediaSource;
import com.github.stormino.persistence.WatchlistItemRecord;
import com.github.stormino.persistence.WatchlistItemRepository;
import com.github.stormino.service.link.xdcc.XdccResults;
import com.github.stormino.service.link.xdcc.XdccSearch;
import com.github.stormino.service.source.MediaSourceProvider;
import com.github.stormino.service.source.MediaSourceRegistry;
import com.github.stormino.util.TitleMatch;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Looks for the titles saved before any source had them ("waiting"): VixSrc by TMDB id, RaiPlay and
 * XDCC by name. A title found anywhere is flagged as available, with the name that found it, so the
 * search page can be opened on it. Runs once a day ({@link WatchlistScheduler}) and on demand. A title
 * saved without knowing where it is (from For you) is looked up right after it is saved.
 */
@Slf4j
@Service
public class WatchlistAvailabilityService {

    /** What a check found: where, and the name to search for it. Empty sources: not yet. */
    public record Found(Set<String> sources, String query) {
        public boolean any() {
            return !sources.isEmpty();
        }
    }

    private final WatchlistItemRepository repository;
    private final WatchlistService watchlist;
    private final MediaSourceRegistry sources;
    private final ObjectProvider<XdccSearch> xdccSearch;
    private final ObjectProvider<XdccResults> xdccResults;
    private final org.springframework.context.ApplicationEventPublisher events;
    /** One title at a time, off the request thread: RaiPlay and XDCC are searched by each name. */
    private final ExecutorService runner = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "watchlist-check");
        t.setDaemon(true);
        return t;
    });

    public WatchlistAvailabilityService(WatchlistItemRepository repository, WatchlistService watchlist,
                                        MediaSourceRegistry sources, ObjectProvider<XdccSearch> xdccSearch,
                                        ObjectProvider<XdccResults> xdccResults,
                                        org.springframework.context.ApplicationEventPublisher events) {
        this.repository = repository;
        this.watchlist = watchlist;
        this.sources = sources;
        this.xdccSearch = xdccSearch;
        this.xdccResults = xdccResults;
        this.events = events;
    }

    @EventListener
    public void onSaved(WatchlistSavedEvent e) {
        runner.submit(() -> checkNew(e.itemId()));
    }

    /**
     * At startup: waiting titles never checked (saved before HoS looked titles up on saving, or a check cut
     * short by a restart) are looked up now, quietly, instead of waiting for the daily check to announce them.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void checkUnchecked() {
        List<WatchlistItemRecord> unchecked = repository.findWaiting().stream()
                .filter(r -> r.getCheckedAt() == null).toList();
        if (!unchecked.isEmpty()) {
            log.info("Watchlist: looking up {} saved title(s) never checked", unchecked.size());
            unchecked.forEach(r -> runner.submit(() -> checkNew(r.getId())));
        }
    }

    /**
     * The check right after saving: where the title is now. Found means it was never really waiting,
     * so no "now available" badge and no notification.
     */
    void checkNew(String id) {
        Optional<WatchlistItemRecord> item = repository.findById(id).filter(r -> r.getWaiting() == 1);
        if (item.isEmpty()) {
            return;
        }
        WatchlistItemRecord r = item.get();
        LocalDateTime now = LocalDateTime.now();
        try {
            Found f = find(r);
            if (f.any()) {
                repository.markFound(id, now, String.join(",", f.sources()), f.query());
                log.info("Watchlist: '{}' just saved, on {}", r.getTitle(), f.sources());
            } else {
                repository.markChecked(id, now);
                log.info("Watchlist: '{}' just saved, no source has it yet", r.getTitle());
            }
        } catch (Exception e) {
            log.warn("Watchlist check of '{}' failed: {}", r.getTitle(), e.getMessage(), e);
            repository.markChecked(id, now);
        }
    }

    /** Checks every user's waiting titles; returns how many became available. */
    public int checkAll() {
        return check(repository.findWaiting());
    }

    /** Checks one user's waiting titles; returns how many became available. */
    public int checkUser(String user) {
        return check(repository.findWaitingByUser(user));
    }

    private int check(List<WatchlistItemRecord> waiting) {
        if (waiting.isEmpty()) {
            log.debug("Watchlist check: nothing waiting");
            return 0;
        }
        // Several users can wait for the same title: look it up once
        Map<String, List<WatchlistItemRecord>> byTitle = new LinkedHashMap<>();
        for (WatchlistItemRecord r : waiting) {
            byTitle.computeIfAbsent(r.getTitleKey(), k -> new ArrayList<>()).add(r);
        }
        log.info("Watchlist check: {} title(s) waiting", byTitle.size());
        int found = 0;
        for (List<WatchlistItemRecord> same : byTitle.values()) {
            WatchlistItemRecord first = same.get(0);
            LocalDateTime now = LocalDateTime.now();
            Found f;
            try {
                f = find(first);
            } catch (Exception e) {
                log.warn("Watchlist check of '{}' failed: {}", first.getTitle(), e.getMessage(), e);
                continue;
            }
            for (WatchlistItemRecord r : same) {
                if (f.any()) {
                    repository.markAvailable(r.getId(), now, String.join(",", f.sources()), f.query());
                    events.publishEvent(new com.github.stormino.service.notify.Notice(r.getUserName(),
                            com.github.stormino.service.notify.Notice.Kind.AVAILABLE,
                            r.getTitle() + (r.getYear() != null ? " (" + r.getYear() + ")" : "") + " can now be downloaded",
                            "Found on " + f.sources().stream().map(WatchlistAvailabilityService::sourceName)
                                    .collect(java.util.stream.Collectors.joining(", ")) + ". It's on your watchlist.",
                            r.getPosterUrl(), "/watchlist"));
                } else {
                    repository.markChecked(r.getId(), now);
                }
            }
            if (f.any()) {
                found++;
                log.info("Watchlist: '{}' can now be downloaded from {} (search \"{}\")",
                        first.getTitle(), f.sources(), f.query());
            }
        }
        log.info("Watchlist check done: {} of {} title(s) now available", found, byTitle.size());
        return found;
    }

    /** Looks the title up on every source. */
    Found find(WatchlistItemRecord r) {
        DownloadTask.ContentType type = DownloadTask.ContentType.valueOf(r.getContentType());
        List<String> names = new ArrayList<>();
        names.add(r.getTitle());
        names.addAll(watchlist.names(r));

        Set<String> where = new LinkedHashSet<>();
        String query = null;

        Optional<MediaSourceProvider> vixsrc = provider(MediaSource.VIXSRC);
        if (vixsrc.isPresent() && r.getTmdbId() != null) {
            ContentMetadata c = ContentMetadata.builder().source(MediaSource.VIXSRC).contentType(type)
                    .tmdbId(r.getTmdbId()).title(r.getTitle()).build();
            if (vixsrc.get().checkAvailability(c, Set.of(VixSrcAvailabilityService.EPISODE_LIST_LANG)).isAvailable()) {
                where.add(MediaSource.VIXSRC.name());
                query = r.getTitle(); // the streaming search goes through TMDB, which knows the saved title
            }
        }

        Optional<MediaSourceProvider> raiplay = provider(MediaSource.RAIPLAY);
        if (raiplay.isPresent()) {
            ContentTypeFilter filter = type == DownloadTask.ContentType.TV ? ContentTypeFilter.TV : ContentTypeFilter.MOVIES;
            for (String name : names) {
                boolean hit = raiplay.get().search(name, filter).stream()
                        .anyMatch(c -> c.isAvailable() && names.stream().anyMatch(n -> TitleMatch.same(n, c.getTitle()))
                                && TitleMatch.yearsMatch(c.getYear(), r.getYear()));
                if (hit) {
                    where.add(MediaSource.RAIPLAY.name());
                    query = query != null ? query : name;
                    break;
                }
            }
        }

        XdccSearch xdcc = xdccSearch.getIfAvailable();
        XdccResults grouping = xdccResults.getIfAvailable();
        if (xdcc != null && grouping != null) {
            for (String name : names) {
                if (name.strip().length() < 3) {
                    continue;
                }
                boolean hit = grouping.group(xdcc.search(name.strip()).hits(), name.strip()).stream()
                        .anyMatch(g -> g.type() == type && !g.releases().isEmpty() && (
                                r.getTmdbId() != null && r.getTmdbId().equals(g.tmdbId())
                                        || names.stream().anyMatch(n -> TitleMatch.same(n, g.title()) || TitleMatch.same(n, g.tmdbTitle()))
                                        && TitleMatch.yearsMatch(g.year(), r.getYear())));
                if (hit) {
                    where.add("XDCC");
                    query = query != null ? query : name;
                    break;
                }
            }
        }
        return new Found(where, query);
    }

    private Optional<MediaSourceProvider> provider(MediaSource source) {
        return sources.all().stream().filter(p -> p.source() == source).findFirst();
    }

    private static String sourceName(String source) {
        return switch (source) {
            case "VIXSRC" -> "VixSrc";
            case "RAIPLAY" -> "RaiPlay";
            default -> source;
        };
    }
}
