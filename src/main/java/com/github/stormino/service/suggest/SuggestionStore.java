package com.github.stormino.service.suggest;

import com.github.stormino.model.DownloadTask.ContentType;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Searches, opened titles, feedback and the last computed suggestions, per user (SQLite). */
public class SuggestionStore {

    static final int KEEP_ACTIVITY = 400;

    public enum Verdict { LIKE, DISLIKE, DISMISS, SEEN }

    public record Feedback(ContentType type, int tmdbId, Verdict verdict, String title, Instant at) {
    }

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public SuggestionStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void recordSearch(String user, String query) {
        insert(user, "SEARCH", query, null, null, null);
    }

    public void recordOpen(String user, ContentType type, int tmdbId, String title) {
        // Opening the same title again only moves it to now
        jdbc.sql("DELETE FROM user_activity WHERE user_name = :u AND kind = 'OPEN' AND content_type = :t AND tmdb_id = :id")
                .param("u", user).param("t", type.name()).param("id", tmdbId).update();
        insert(user, "OPEN", null, type, tmdbId, title);
    }

    private void insert(String user, String kind, String query, ContentType type, Integer tmdbId, String title) {
        jdbc.sql("""
                INSERT INTO user_activity (id, user_name, kind, query, content_type, tmdb_id, title, at)
                VALUES (:id, :u, :k, :q, :t, :tmdb, :title, :at)""")
                .param("id", UUID.randomUUID().toString()).param("u", user).param("k", kind).param("q", query)
                .param("t", type == null ? null : type.name()).param("tmdb", tmdbId).param("title", title)
                .param("at", LocalDateTime.now().toString()).update();
        jdbc.sql("""
                DELETE FROM user_activity WHERE user_name = :u AND id NOT IN
                  (SELECT id FROM user_activity WHERE user_name = :u ORDER BY at DESC LIMIT :keep)""")
                .param("u", user).param("keep", KEEP_ACTIVITY).update();
    }

    /** Titles the user opened, newest first. */
    public List<Signal> opened(String user) {
        return jdbc.sql("SELECT content_type, tmdb_id, title, at FROM user_activity WHERE user_name = :u AND kind = 'OPEN' "
                        + "AND tmdb_id IS NOT NULL ORDER BY at DESC")
                .param("u", user)
                .query((rs, n) -> new Signal(ContentType.valueOf(rs.getString(1)), rs.getInt(2), rs.getString(3),
                        Signal.Kind.OPENED, 1, instant(rs.getString(4))))
                .list();
    }

    public List<String> recentSearches(String user, int limit) {
        return jdbc.sql("SELECT query FROM user_activity WHERE user_name = :u AND kind = 'SEARCH' ORDER BY at DESC LIMIT :n")
                .param("u", user).param("n", limit).query(String.class).list();
    }

    public void feedback(String user, ContentType type, int tmdbId, Verdict verdict, String title) {
        jdbc.sql("""
                INSERT INTO suggestion_feedback (user_name, content_type, tmdb_id, verdict, title, at)
                VALUES (:u, :t, :id, :v, :title, :at)
                ON CONFLICT (user_name, content_type, tmdb_id) DO UPDATE SET verdict = excluded.verdict,
                  title = excluded.title, at = excluded.at""")
                .param("u", user).param("t", type.name()).param("id", tmdbId).param("v", verdict.name())
                .param("title", title).param("at", LocalDateTime.now().toString()).update();
    }

    public boolean undo(String user, ContentType type, int tmdbId) {
        return jdbc.sql("DELETE FROM suggestion_feedback WHERE user_name = :u AND content_type = :t AND tmdb_id = :id")
                .param("u", user).param("t", type.name()).param("id", tmdbId).update() > 0;
    }

    public List<Feedback> feedback(String user) {
        return jdbc.sql("SELECT content_type, tmdb_id, verdict, title, at FROM suggestion_feedback WHERE user_name = :u")
                .param("u", user)
                .query((rs, n) -> new Feedback(ContentType.valueOf(rs.getString(1)), rs.getInt(2),
                        Verdict.valueOf(rs.getString(3)), rs.getString(4), instant(rs.getString(5))))
                .list();
    }

    /** The user's watchlist titles that have a TMDB id. */
    public List<Signal> watchlist(String user) {
        return jdbc.sql("SELECT content_type, tmdb_id, title, created_at FROM watchlist_item WHERE user_name = :u "
                        + "AND tmdb_id IS NOT NULL")
                .param("u", user)
                .query((rs, n) -> new Signal(ContentType.valueOf(rs.getString(1)), rs.getInt(2), rs.getString(3),
                        Signal.Kind.WATCHLIST, 1, instant(rs.getString(4))))
                .list();
    }

    /** Shows HoS monitors and titles it downloaded: the household's library, as far as HoS knows it. */
    public List<Signal> household() {
        List<Signal> out = new ArrayList<>(jdbc.sql("SELECT tmdb_id, title FROM monitored_show WHERE tmdb_id IS NOT NULL")
                .query((rs, n) -> new Signal(ContentType.TV, rs.getInt(1), rs.getString(2), Signal.Kind.LIBRARY, 1, null))
                .list());
        out.addAll(jdbc.sql("SELECT content_type, tmdb_id, MAX(title) FROM download_task WHERE tmdb_id > 0 "
                        + "GROUP BY content_type, tmdb_id")
                .query((rs, n) -> new Signal(ContentType.valueOf(rs.getString(1)), rs.getInt(2), rs.getString(3),
                        Signal.Kind.LIBRARY, 1, null))
                .list());
        return out;
    }

    /** Everyone HoS has seen: watchlist owners, searchers, and users with suggestions. */
    public List<String> users() {
        return jdbc.sql("""
                SELECT user_name FROM watchlist_item UNION SELECT user_name FROM user_activity
                UNION SELECT user_name FROM suggestion_feedback UNION SELECT user_name FROM suggestion_snapshot""")
                .query(String.class).list();
    }

    public Optional<Suggestions> snapshot(String user) {
        return jdbc.sql("SELECT payload FROM suggestion_snapshot WHERE user_name = :u").param("u", user)
                .query(String.class).optional().map(p -> json.readValue(p, Suggestions.class));
    }

    public void saveSnapshot(String user, Suggestions s) {
        jdbc.sql("""
                INSERT INTO suggestion_snapshot (user_name, computed_at, payload) VALUES (:u, :at, :p)
                ON CONFLICT (user_name) DO UPDATE SET computed_at = excluded.computed_at, payload = excluded.payload""")
                .param("u", user).param("at", s.computedAt().toString()).param("p", json.writeValueAsString(s)).update();
    }

    static Instant instant(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        try {
            return s.matches("\\d+") ? Instant.ofEpochMilli(Long.parseLong(s))
                    : LocalDateTime.parse(s.replace(' ', 'T')).atZone(ZoneId.systemDefault()).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
