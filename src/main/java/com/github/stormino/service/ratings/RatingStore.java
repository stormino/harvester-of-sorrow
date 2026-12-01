package com.github.stormino.service.ratings;

import com.github.stormino.model.DownloadTask.ContentType;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** What MDBList said so far, per TMDB title (SQLite). */
public class RatingStore {

    /** A kept answer: the scores and when MDBList gave them. */
    public record Kept(TitleRating rating, LocalDateTime at) {
    }

    private static final String COLUMNS = "tomatometer, audience, imdb, imdb_votes, metacritic, letterboxd, score, age_rating, awards";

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
        Map<ContentType, List<Integer>> byType = keys.stream().collect(Collectors.groupingBy(TitleKey::type,
                Collectors.mapping(TitleKey::tmdbId, Collectors.toList())));
        byType.forEach((type, ids) -> jdbc.sql("SELECT tmdb_id, fetched_at, " + COLUMNS
                        + " FROM title_rating WHERE content_type = :t AND tmdb_id IN (:ids)")
                .param("t", type.name()).param("ids", ids)
                .query((rs, i) -> {
                    out.put(new TitleKey(type, rs.getInt("tmdb_id")).toString(),
                            new Kept(rating(rs), LocalDateTime.parse(rs.getString("fetched_at"))));
                    return null;
                }).list());
        return out;
    }

    private static TitleRating rating(ResultSet rs) throws SQLException {
        return new TitleRating(integer(rs, "tomatometer"), integer(rs, "audience"), integer(rs, "imdb"),
                integer(rs, "imdb_votes"), integer(rs, "metacritic"), integer(rs, "letterboxd"), integer(rs, "score"),
                integer(rs, "age_rating"), rs.getString("awards"));
    }

    private static Integer integer(ResultSet rs, String column) throws SQLException {
        Object v = rs.getObject(column);
        return v == null ? null : ((Number) v).intValue();
    }

    /**
     * Keeps an answer. A value MDBList left out keeps the one it gave before: it sometimes loses a score for a
     * while (The Matrix's Tomatometer in December 2026).
     */
    public void save(TitleKey key, TitleRating r, LocalDateTime at) {
        jdbc.sql("INSERT INTO title_rating (content_type, tmdb_id, fetched_at, " + COLUMNS + """
                        ) VALUES (:t, :id, :at, :tomatometer, :audience, :imdb, :imdbVotes, :metacritic, :letterboxd,
                                  :score, :ageRating, :awards)
                        ON CONFLICT (content_type, tmdb_id) DO UPDATE SET fetched_at = excluded.fetched_at,
                          tomatometer = coalesce(excluded.tomatometer, tomatometer),
                          audience = coalesce(excluded.audience, audience),
                          imdb = coalesce(excluded.imdb, imdb),
                          imdb_votes = coalesce(excluded.imdb_votes, imdb_votes),
                          metacritic = coalesce(excluded.metacritic, metacritic),
                          letterboxd = coalesce(excluded.letterboxd, letterboxd),
                          score = coalesce(excluded.score, score),
                          age_rating = coalesce(excluded.age_rating, age_rating),
                          awards = coalesce(excluded.awards, awards)""")
                .param("t", key.type().name()).param("id", key.tmdbId()).param("at", at.toString())
                .param("tomatometer", r.tomatometer()).param("audience", r.audience()).param("imdb", r.imdb())
                .param("imdbVotes", r.imdbVotes()).param("metacritic", r.metacritic()).param("letterboxd", r.letterboxd())
                .param("score", r.score()).param("ageRating", r.ageRating()).param("awards", r.awards())
                .update();
    }
}
