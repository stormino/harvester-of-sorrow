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
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Reads what a user has in Jellyfin and what they did with it: watched, how much of a show,
 * favourites, when last played. Titles without a TMDB id are skipped.
 */
@Slf4j
public class JellyfinClient {

    /**
     * One film or show in the user's Jellyfin library.
     *
     * @param watched    0..1: a film played, or the share of a show's episodes played
     * @param lastPlayed when it was last played, or null
     */
    public record Item(ContentType type, int tmdbId, String title, Integer year, double watched, boolean favourite,
                       Instant lastPlayed) {
    }

    private final OkHttpClient http;
    private final ObjectMapper json;
    private final HttpUrl base;
    private final String apiKey;
    private final Map<String, String> userMap = new HashMap<>();

    public JellyfinClient(OkHttpClient http, ObjectMapper json, AppProperties.Jellyfin config) {
        this.http = http;
        this.json = json;
        this.base = config.isConfigured() ? HttpUrl.parse(config.getUrl().strip().replaceAll("/+$", "") + "/") : null;
        this.apiKey = config.getApiKey() == null ? "" : config.getApiKey().strip();
        for (String pair : (config.getUsers() == null ? "" : config.getUsers()).split(",")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && !kv[0].isBlank() && !kv[1].isBlank()) {
                userMap.put(kv[0].strip().toLowerCase(Locale.ROOT), kv[1].strip());
            }
        }
    }

    public boolean enabled() {
        return base != null;
    }

    /**
     * The Jellyfin user for a HoS user: JELLYFIN_USERS, else the same name; the "default" user (no
     * login proxy) gets the only Jellyfin user when there is exactly one.
     */
    public Optional<String> userId(String hosUser) {
        Optional<JsonNode> users = get("Users", Map.of());
        if (users.isEmpty()) {
            return Optional.empty();
        }
        String wanted = userMap.getOrDefault(hosUser.toLowerCase(Locale.ROOT), hosUser);
        List<JsonNode> all = new ArrayList<>();
        users.get().forEach(all::add);
        for (JsonNode u : all) {
            if (u.path("Name").asString("").equalsIgnoreCase(wanted)) {
                return Optional.of(u.path("Id").asString());
            }
        }
        if (hosUser.equals("default") && all.size() == 1) {
            return Optional.of(all.get(0).path("Id").asString());
        }
        log.info("Jellyfin: no user matches {} (set JELLYFIN_USERS)", hosUser);
        return Optional.empty();
    }

    /** The user's films and shows. Empty when Jellyfin is off, unreachable or the user is unknown. */
    public List<Item> library(String hosUser) {
        if (!enabled()) {
            return List.of();
        }
        Optional<String> id = userId(hosUser);
        if (id.isEmpty()) {
            return List.of();
        }
        Optional<JsonNode> page = get("Items", Map.of(
                "userId", id.get(),
                "Recursive", "true",
                "IncludeItemTypes", "Movie,Series",
                "Fields", "ProviderIds,RecursiveItemCount",
                "EnableUserData", "true",
                "EnableImages", "false"));
        return page.map(p -> parseItems(p.path("Items"))).orElse(List.of());
    }

    static List<Item> parseItems(JsonNode items) {
        List<Item> out = new ArrayList<>();
        for (JsonNode n : items) {
            String tmdb = n.path("ProviderIds").path("Tmdb").asString("");
            if (!tmdb.matches("\\d+")) {
                continue;
            }
            boolean series = n.path("Type").asString("").equals("Series");
            JsonNode ud = n.path("UserData");
            double watched;
            if (series) {
                int total = n.path("RecursiveItemCount").asInt(0);
                int unplayed = ud.path("UnplayedItemCount").asInt(total);
                watched = ud.path("Played").asBoolean(false) ? 1
                        : total > 0 ? Math.max(0, Math.min(1, (total - unplayed) / (double) total))
                        : ud.path("PlayedPercentage").asDouble(0) / 100;
            } else {
                watched = ud.path("Played").asBoolean(false) || ud.path("PlayCount").asInt(0) > 0 ? 1
                        : ud.path("PlaybackPositionTicks").asLong(0) > 0 ? 0.3 : 0;
            }
            Instant last = null;
            String lp = ud.path("LastPlayedDate").asString("");
            if (!lp.isEmpty()) {
                try {
                    last = OffsetDateTime.parse(lp).toInstant();
                } catch (RuntimeException ignored) {
                    // unparsable date: treat as unknown
                }
            }
            int year = n.path("ProductionYear").asInt(0);
            out.add(new Item(series ? ContentType.TV : ContentType.MOVIE, Integer.parseInt(tmdb),
                    n.path("Name").asString(""), year > 0 ? year : null, watched,
                    ud.path("IsFavorite").asBoolean(false), last));
        }
        return out;
    }

    private Optional<JsonNode> get(String path, Map<String, String> params) {
        HttpUrl.Builder url = base.newBuilder().addPathSegments(path);
        params.forEach(url::addQueryParameter);
        Request req = new Request.Builder().url(url.build())
                .header("Authorization", "MediaBrowser Client=\"HoS\", Token=\"" + apiKey + "\"")
                .build();
        try (Response r = http.newCall(req).execute()) {
            if (!r.isSuccessful()) {
                log.warn("Jellyfin {} answered {}", path, r.code());
                return Optional.empty();
            }
            return Optional.of(json.readTree(r.body().string()));
        } catch (IOException | RuntimeException e) {
            log.warn("Jellyfin {} failed: {}", path, e.getMessage());
            return Optional.empty();
        }
    }
}
