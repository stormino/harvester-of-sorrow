package com.github.stormino.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.github.stormino.config.AppProperties;
import com.github.stormino.model.AvailabilityResult;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Determines whether a TMDB id is currently served by VixSrc.
 *
 * <p>VixSrc's per-content endpoints (e.g. {@code /movie/{tmdbId}}) now return
 * 200 even for content that isn't actually available, so the previous HEAD-
 * based probe is unreliable.  Instead we hit the list endpoint
 * {@code /api/list/{type}?lang={lang}}, which returns the full set of
 * {@code {tmdb_id, imdb_id}} entries currently online.  Membership in that
 * list is the authoritative signal.
 *
 * <p>Lists are cached per {@code (type, language)} for {@link #CACHE_TTL}
 * to avoid re-fetching them on every search result.
 */
@Slf4j
@Service
public class VixSrcAvailabilityService {

    private static final Duration CACHE_TTL = Duration.ofHours(1);

    private final OkHttpClient httpClient;
    private final AppProperties properties;
    private final ObjectMapper objectMapper;

    private final ConcurrentHashMap<CacheKey, CachedList> cache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<CacheKey, Object>     fetchLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ProbeKey, CachedProbe> probeCache = new ConcurrentHashMap<>();

    /** {@code "src":"/embed/610994?token=…&lang=en&…"} → {@code en}. */
    private static final Pattern EMBED_LANG_PATTERN = Pattern.compile("\"src\"\\s*:\\s*\"[^\"]*[?&]lang=([a-z]{2,3})");

    public VixSrcAvailabilityService(OkHttpClient httpClient,
                                     AppProperties properties,
                                     ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public AvailabilityResult checkMovieAvailability(int tmdbId, Set<String> languages) {
        return check("movie", tmdbId, languages);
    }

    public AvailabilityResult checkTvAvailability(int tmdbId, Set<String> languages) {
        return check("tv", tmdbId, languages);
    }

    /**
     * Every title VixSrc's catalogue lists (Italian audio, or the download language), from the
     * cached lists: for checking many titles at once without probing each.
     */
    public Set<Integer> catalogue(boolean tv) {
        String type = tv ? "tv" : "movie";
        Set<Integer> all = new HashSet<>(getOrFetch(type, EPISODE_LIST_LANG));
        properties.getDownload().getDefaultLanguageList().stream()
                .filter(l -> !l.equals(EPISODE_LIST_LANG))
                .forEach(l -> all.addAll(getOrFetch(type, l)));
        return all;
    }

    private AvailabilityResult check(String type, int tmdbId, Set<String> languages) {
        Set<String> available = new HashSet<>();
        for (String language : languages) {
            Set<Integer> ids = getOrFetch(type, language);
            if (ids.contains(tmdbId)) {
                available.add(language);
            }
        }
        if (available.isEmpty()) {
            // The catalogue list only covers titles with Italian audio; VixSrc also
            // serves titles in their original language only (e.g. "Being Erica").
            probe(type, tmdbId).ifPresent(available::add);
        }
        return AvailabilityResult.builder()
                .available(!available.isEmpty())
                .availableLanguages(available)
                .build();
    }

    private Set<Integer> getOrFetch(String type, String language) {
        CacheKey key = new CacheKey(type, language);
        CachedList cached = cache.get(key);
        if (cached != null && !isExpired(cached.fetchedAt())) {
            return cached.tmdbIds();
        }
        // Per-key lock: if N threads race here simultaneously, only the first
        // actually fetches; the rest wait, then find a fresh entry in the cache.
        synchronized (fetchLocks.computeIfAbsent(key, k -> new Object())) {
            cached = cache.get(key);
            if (cached != null && !isExpired(cached.fetchedAt())) {
                return cached.tmdbIds();
            }
            Set<Integer> fresh = fetch(type, language);
            if (!fresh.isEmpty()) {
                cache.put(key, new CachedList(fresh, Instant.now()));
            }
            return fresh;
        }
    }

    private Set<Integer> fetch(String type, String language) {
        String url = String.format("%s/api/list/%s?lang=%s",
                properties.getExtractor().getBaseUrl(), type, language);
        Request request = new Request.Builder().url(url).build();

        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                log.warn("VixSrc list API returned HTTP {} for {}", response.code(), url);
                return Set.of();
            }
            String body = response.body() != null ? response.body().string() : "[]";
            List<ListEntry> entries = objectMapper.readValue(body, new TypeReference<>() {});
            Set<Integer> ids = entries.stream()
                    .map(ListEntry::tmdbId)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());
            log.info("VixSrc {} list (lang={}): {} entries", type, language, ids.size());
            return ids;
        } catch (Exception e) {
            log.error("Failed to fetch VixSrc list type={} lang={}: {}", type, language, e.getMessage());
            return Set.of();
        }
    }

    /**
     * Asks VixSrc directly whether it serves a title: {@code /api/movie/{id}} or, for
     * shows, {@code /api/tv/{id}/1/1}. The API answers 404 for titles it doesn't have
     * (unlike the HTML pages, which always answer 200), and 200 with the embed
     * {@code src} otherwise. Returns the embed's language, cached for {@link #CACHE_TTL}.
     */
    private Optional<String> probe(String type, int tmdbId) {
        ProbeKey key = new ProbeKey(type, tmdbId);
        CachedProbe cached = probeCache.get(key);
        if (cached != null && !isExpired(cached.fetchedAt())) {
            return cached.language();
        }
        String path = "tv".equals(type) ? "tv/" + tmdbId + "/1/1" : "movie/" + tmdbId;
        String url = properties.getExtractor().getBaseUrl() + "/api/" + path;
        Request request = new Request.Builder().url(url).build();
        try (Response response = httpClient.newCall(request).execute()) {
            Optional<String> language = Optional.empty();
            if (response.isSuccessful() && response.body() != null) {
                Matcher m = EMBED_LANG_PATTERN.matcher(response.body().string());
                if (m.find()) {
                    language = Optional.of(m.group(1));
                }
            } else if (response.code() != 404) {
                // Transient failure: don't cache, try again on the next search.
                log.warn("VixSrc probe returned HTTP {} for {}", response.code(), url);
                return Optional.empty();
            }
            log.debug("VixSrc probe {} {}: {}", type, tmdbId, language.orElse("not available"));
            probeCache.put(key, new CachedProbe(language, Instant.now()));
            return language;
        } catch (Exception e) {
            log.warn("VixSrc probe failed for {}: {}", url, e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Returns the set of (season, episode) pairs that VixSrc actually has for a given show.
     *
     * <p>Calls {@code /api/list/episode?lang={lang}} — same pattern as the movie/TV list
     * endpoints.  The response is the full catalogue for that language; we filter
     * client-side by {@code tmdb_id}.  Results are cached per language for {@link #CACHE_TTL}.
     * Falls back to an empty set on any error so callers can degrade gracefully.
     */
    public Set<EpisodeKey> fetchAvailableEpisodes(int tmdbId, String language) {
        Set<EpisodeEntry> entries = getOrFetchEpisodes(language);
        Set<EpisodeKey> keys = entries.stream()
                .filter(e -> Objects.equals(e.tmdbId(), tmdbId))
                .map(e -> new EpisodeKey(e.season(), e.episode()))
                .collect(Collectors.toSet());
        log.info("VixSrc episode list filtered tmdbId={} lang={}: {} episode(s) matched", tmdbId, language, keys.size());
        return keys;
    }

    private final ConcurrentHashMap<String, CachedEpisodeList> episodeCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> episodeFetchLocks = new ConcurrentHashMap<>();

    private Set<EpisodeEntry> getOrFetchEpisodes(String language) {
        CachedEpisodeList cached = episodeCache.get(language);
        if (cached != null && !isExpired(cached.fetchedAt())) {
            return cached.entries();
        }
        synchronized (episodeFetchLocks.computeIfAbsent(language, k -> new Object())) {
            cached = episodeCache.get(language);
            if (cached != null && !isExpired(cached.fetchedAt())) {
                return cached.entries();
            }
            Set<EpisodeEntry> fresh = fetchEpisodes(language);
            episodeCache.put(language, new CachedEpisodeList(fresh, Instant.now()));
            return fresh;
        }
    }

    private boolean isExpired(Instant fetchedAt) {
        return Duration.between(fetchedAt, Instant.now()).compareTo(CACHE_TTL) >= 0;
    }

    private Set<EpisodeEntry> fetchEpisodes(String language) {
        String url = String.format("%s/api/list/episode?lang=%s",
                properties.getExtractor().getBaseUrl(), language);
        Request request = new Request.Builder().url(url).build();
        try (Response response = httpClient.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                log.warn("VixSrc episode list returned HTTP {} for lang={}", response.code(), language);
                return Set.of();
            }
            String body = response.body() != null ? response.body().string() : "[]";
            List<EpisodeEntry> entries = objectMapper.readValue(body, new TypeReference<>() {});
            Set<EpisodeEntry> result = entries.stream()
                    .filter(e -> e.tmdbId() != null && e.season() != null && e.episode() != null)
                    .collect(Collectors.toSet());
            log.info("VixSrc episode list lang={}: {} entries", language, result.size());
            return result;
        } catch (Exception e) {
            log.error("Failed to fetch VixSrc episode list lang={}: {}", language, e.getMessage());
            return Set.of();
        }
    }

    public static final String EPISODE_LIST_LANG = "it";

    public record EpisodeKey(int season, int episode) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ListEntry(@JsonProperty("tmdb_id") Integer tmdbId,
                             @JsonProperty("imdb_id") String imdbId) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record EpisodeEntry(@JsonProperty("tmdb_id") Integer tmdbId,
                                @JsonProperty("s") Integer season,
                                @JsonProperty("e") Integer episode) {}

    private record CacheKey(String type, String language) {}

    private record ProbeKey(String type, int tmdbId) {}

    private record CachedProbe(Optional<String> language, Instant fetchedAt) {}

    private record CachedList(Set<Integer> tmdbIds, Instant fetchedAt) {}

    private record CachedEpisodeList(Set<EpisodeEntry> entries, Instant fetchedAt) {}
}
