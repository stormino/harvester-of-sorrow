package com.github.stormino.service.ratings;

import com.github.stormino.model.DownloadTask.ContentType;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** The ratings asked so far, per TMDB title (SQLite). */
public class RatingStore {

    /** A kept answer: the scores and when MDBList gave them. */
    public record Kept(TitleRating rating, LocalDateTime at) {
    }

    private final JdbcClient jdbc;

    public RatingStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What is kept for these titles ("MOVIE:603"), by key; titles never asked are missing. */
    public Map<String, Kept> find(Collection<TitleKey> keys) {
        Map<String, Kept> out = new HashMap<>();
        if (keys.isEmpty()) {
            return out;
        }
        // One query per type: SQLite has no tuple IN with a list parameter
        Map<ContentType, java.util.List<Integer>> byType = keys.stream().collect(Collectors.groupingBy(TitleKey::type,
                Collectors.mapping(TitleKey::tmdbId, Collectors.toList())));
        byType.forEach((type, ids) -> jdbc.sql("""
                        SELECT tmdb_id, tomatometer, audience, fetched_at FROM title_rating
                        WHERE content_type = :t AND tmdb_id IN (:ids)""")
                .param("t", type.name()).param("ids", ids)
                .query((rs, i) -> {
                    Integer critics = (Integer) rs.getObject("tomatometer");
                    Integer audience = (Integer) rs.getObject("audience");
                    out.put(new TitleKey(type, rs.getInt("tmdb_id")).toString(), new Kept(new TitleRating(critics, audience),
                            LocalDateTime.parse(rs.getString("fetched_at"))));
                    return null;
                }).list());
        return out;
    }

    public void save(TitleKey key, TitleRating rating, LocalDateTime at) {
        jdbc.sql("""
                INSERT INTO title_rating (content_type, tmdb_id, tomatometer, audience, fetched_at)
                VALUES (:t, :id, :c, :a, :at)
                ON CONFLICT (content_type, tmdb_id) DO UPDATE SET
                  tomatometer = excluded.tomatometer, audience = excluded.audience, fetched_at = excluded.fetched_at""")
                .param("t", key.type().name()).param("id", key.tmdbId()).param("c", rating.tomatometer())
                .param("a", rating.audience()).param("at", at.toString()).update();
    }
}
