package com.github.stormino.service.lists;

import com.github.stormino.api.ApiException;
import com.github.stormino.api.dto.WatchlistItemDto;
import com.github.stormino.api.dto.WatchlistRequest;
import com.github.stormino.config.AppProperties;
import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.service.VixSrcAvailabilityService;
import com.github.stormino.service.WatchlistService;
import com.github.stormino.service.suggest.SuggestionService;
import com.github.stormino.service.suggest.Suggestions;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * MDBList lists in "For you": a user follows lists (found by search, or among the most liked), each becomes a row,
 * and a list can add the titles that join it to the user's watchlist (checked every day).
 */
@Slf4j
@Service
public class ListService {

    /** What the lists dialog shows. */
    @Schema(name = "FollowedLists")
    public record View(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "MDBLIST_API_KEY is set") boolean available,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<FollowedList> lists) {
    }

    @Schema(name = "FollowedList")
    public record FollowedList(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) ListInfo list,
                               @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "New titles on the list are added to the watchlist")
                               boolean autoWatchlist) {
    }

    static final int MAX_LISTS = 12;
    static final int ROW = 30;
    /** Titles looked at (newest first) when checking a list for new ones. */
    static final int CHECK = 50;
    /** At most this many titles join the watchlist from one list in one day (a list can be reshuffled). */
    static final int MAX_NEW_PER_DAY = 10;
    static final int MAX_SEEN = 3000;
    static final Duration KEEP_ROWS = Duration.ofHours(6);

    private final MdbListLists mdblist;
    private final ListStore store;
    private final boolean available;
    private final Function<String, Set<String>> hidden;
    private final Function<String, Set<String>> watchlist;
    private final BiConsumer<String, WatchlistRequest> addToWatchlist;
    private final BiPredicate<ContentType, Integer> onVixSrc;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final Map<Integer, Kept> items = new ConcurrentHashMap<>();

    private record Kept(List<ListEntry> entries, Instant at) {
    }

    @Autowired
    public ListService(JdbcClient jdbc, ObjectMapper json, AppProperties properties, SuggestionService suggestions,
                       WatchlistService watchlist, VixSrcAvailabilityService vixsrc,
                       org.springframework.context.ApplicationEventPublisher events) {
        this(new MdbListLists(new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(20)).build(), json,
                        HttpUrl.get("https://api.mdblist.com/"), properties.getRatings().getApiKey()),
                new ListStore(jdbc, json), properties.getRatings().isConfigured(), suggestions::hidden,
                user -> watchlist.list(user).stream().map(WatchlistItemDto::titleKey).collect(Collectors.toSet()),
                watchlist::add,
                (type, id) -> vixsrc.catalogue(type == ContentType.TV).contains(id), Clock.systemDefaultZone(), events);
    }

    ListService(MdbListLists mdblist, ListStore store, boolean available, Function<String, Set<String>> hidden,
                Function<String, Set<String>> watchlist, BiConsumer<String, WatchlistRequest> addToWatchlist,
                BiPredicate<ContentType, Integer> onVixSrc, Clock clock,
                org.springframework.context.ApplicationEventPublisher events) {
        this.mdblist = mdblist;
        this.store = store;
        this.available = available;
        this.hidden = hidden;
        this.watchlist = watchlist;
        this.addToWatchlist = addToWatchlist;
        this.onVixSrc = onVixSrc;
        this.clock = clock;
        this.events = events;
    }

    public View view(String user) {
        if (!available) {
            return new View(false, List.of());
        }
        return new View(true, store.followed(user).stream().map(f -> new FollowedList(f.list(), f.autoWatchlist())).toList());
    }

    /** Public lists by name; the most liked when the query is blank. The user's own lists come first. */
    public List<ListInfo> search(String query) {
        requireAvailable();
        try {
            List<ListInfo> out = new ArrayList<>();
            if (query == null || query.isBlank()) {
                out.addAll(mdblist.mine());
            }
            out.addAll(mdblist.search(query));
            return out.stream().collect(Collectors.toMap(ListInfo::id, l -> l, (a, b) -> a, java.util.LinkedHashMap::new))
                    .values().stream().toList();
        } catch (IOException e) {
            throw unreachable(e);
        }
    }

    public View follow(String user, int listId, boolean autoWatchlist) {
        requireAvailable();
        if (store.find(user, listId).isEmpty() && store.followed(user).size() >= MAX_LISTS) {
            throw ApiException.conflict("You can follow up to " + MAX_LISTS + " lists: remove one first");
        }
        try {
            ListInfo info = mdblist.info(listId).orElseThrow(() -> ApiException.notFound("List", String.valueOf(listId)));
            // What is on the list today is not "new": only titles added from now on join the watchlist
            Set<String> seen = autoWatchlist ? newest(listId) : Set.of();
            store.follow(user, info, autoWatchlist, seen, LocalDateTime.now(clock));
            log.info("Lists of '{}': following '{}' ({}){}", user, info.name(), listId,
                    autoWatchlist ? ", new titles join the watchlist" : "");
            return view(user);
        } catch (IOException e) {
            throw unreachable(e);
        }
    }

    public View setAutoWatchlist(String user, int listId, boolean autoWatchlist) {
        ListStore.Followed f = store.find(user, listId).orElseThrow(() -> ApiException.notFound("List", String.valueOf(listId)));
        Set<String> seen = f.seen();
        if (autoWatchlist && !f.autoWatchlist()) {
            try {
                seen = new LinkedHashSet<>(seen);
                seen.addAll(newest(listId));
            } catch (IOException e) {
                throw unreachable(e);
            }
        }
        store.update(user, listId, autoWatchlist, cap(seen));
        return view(user);
    }

    public View unfollow(String user, int listId) {
        store.unfollow(user, listId);
        return view(user);
    }

    /** A row per followed list, in the order they were followed; titles the user turned down are left out. */
    public List<Suggestions.Row> rows(String user) {
        if (!available) {
            return List.of();
        }
        Set<String> no = hidden.apply(user);
        List<Suggestions.Row> rows = new ArrayList<>();
        for (ListStore.Followed f : store.followed(user)) {
            List<Suggestions.Item> row = entries(f.list().id()).stream().filter(e -> !no.contains(e.key()))
                    .map(this::item).toList();
            if (!row.isEmpty()) {
                rows.add(new Suggestions.Row("list-" + f.list().id(), "LIST", f.list().name(),
                        f.list().owner() != null ? "MDBList · by " + f.list().owner() : "MDBList", row));
            }
        }
        return rows;
    }

    /** Every day: the titles that joined auto lists go to the watchlist (as waiting until a source has them). */
    public void checkAll() {
        if (!available) {
            return;
        }
        for (String user : store.usersWithAutoLists()) {
            try {
                check(user);
            } catch (RuntimeException e) {
                log.warn("Lists of '{}': check failed: {}", user, e.getMessage());
            }
        }
    }

    int check(String user) {
        int added = 0;
        Set<String> skip = new java.util.HashSet<>(hidden.apply(user));
        skip.addAll(watchlist.apply(user));
        for (ListStore.Followed f : store.followed(user)) {
            if (!f.autoWatchlist()) {
                continue;
            }
            List<ListEntry> current;
            try {
                current = mdblist.items(f.list().id(), CHECK, true);
            } catch (IOException e) {
                log.warn("Lists of '{}': cannot read '{}': {}", user, f.list().name(), e.getMessage());
                continue;
            }
            List<ListEntry> fresh = current.stream().filter(e -> !f.seen().contains(e.key()) && !skip.contains(e.key()))
                    .limit(MAX_NEW_PER_DAY).toList();
            for (ListEntry e : fresh) {
                addToWatchlist.accept(user, request(e));
                skip.add(e.key());
                added++;
            }
            if (!fresh.isEmpty()) {
                events.publishEvent(new com.github.stormino.service.notify.Notice(user,
                        com.github.stormino.service.notify.Notice.Kind.LISTS,
                        fresh.size() == 1 ? fresh.getFirst().title() + " added to your watchlist"
                                : fresh.size() + " titles added to your watchlist",
                        "New on " + f.list().name() + ": " + fresh.stream().map(ListEntry::title).collect(Collectors.joining(", ")),
                        fresh.size() == 1 ? fresh.getFirst().posterUrl() : null, "/watchlist"));
                log.info("Lists of '{}': {} new from '{}' added to the watchlist: {}", user, fresh.size(),
                        f.list().name(), fresh.stream().map(ListEntry::title).toList());
            }
            Set<String> seen = new LinkedHashSet<>(f.seen());
            current.forEach(e -> seen.add(e.key()));
            store.update(user, f.list().id(), true, cap(seen));
        }
        return added;
    }

    private Set<String> newest(int listId) throws IOException {
        return mdblist.items(listId, CHECK, true).stream().map(ListEntry::key)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private List<ListEntry> entries(int listId) {
        Instant now = clock.instant();
        Kept k = items.get(listId);
        if (k != null && k.at().plus(KEEP_ROWS).isAfter(now)) {
            return k.entries();
        }
        try {
            List<ListEntry> fresh = mdblist.items(listId, ROW, false);
            items.put(listId, new Kept(fresh, now));
            return fresh;
        } catch (IOException e) {
            log.warn("Lists: cannot read list {}: {}", listId, e.getMessage());
            return k != null ? k.entries() : List.of();
        }
    }

    private Suggestions.Item item(ListEntry e) {
        List<String> tags = new ArrayList<>();
        String genre = e.genres().isEmpty() ? (e.type() == ContentType.TV ? "Show" : "Film") : genre(e.genres().getFirst());
        tags.add(genre);
        if (e.language() != null && !e.language().equals("en")) {
            String lang = Locale.forLanguageTag(e.language()).getDisplayLanguage(Locale.ENGLISH);
            if (!lang.isBlank()) {
                tags.add(lang);
            }
        }
        String reason = e.score() != null ? genre + " · MDBList score " + e.score() : genre;
        return new Suggestions.Item(e.key(), e.type(), e.tmdbId(), e.title(), null, e.year(), e.releaseDate(),
                e.overview(), e.posterUrl(), null, e.votes() >= 10 ? e.rating() : null, e.votes(), reason, tags,
                onVixSrc.test(e.type(), e.tmdbId()), false);
    }

    /** "science-fiction" → "Science fiction". */
    static String genre(String slug) {
        String s = slug.replace('-', ' ').strip();
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static WatchlistRequest request(ListEntry e) {
        LocalDate release = null;
        try {
            release = e.releaseDate() == null ? null : LocalDate.parse(e.releaseDate());
        } catch (DateTimeParseException ignored) {
            // MDBList sometimes gives only a year
        }
        String external = "https://www.themoviedb.org/" + (e.type() == ContentType.TV ? "tv" : "movie") + "/" + e.tmdbId();
        return new WatchlistRequest(e.key(), e.type(), e.tmdbId(), e.title(), e.year(), e.overview(), e.rating(),
                e.posterUrl(), external, List.of(), release, List.of(e.title()), false);
    }

    private static Set<String> cap(Set<String> seen) {
        if (seen.size() <= MAX_SEEN) {
            return seen;
        }
        return seen.stream().skip(seen.size() - MAX_SEEN).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static ApiException unreachable(IOException e) {
        return new ApiException(HttpStatus.BAD_GATEWAY, "Could not reach MDBList (" + e.getMessage() + "): try again later");
    }

    private void requireAvailable() {
        if (!available) {
            throw ApiException.conflict("MDBList lists need MDBLIST_API_KEY");
        }
    }
}
