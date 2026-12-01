package com.github.stormino.service.lists;

import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The lists each user follows (SQLite). */
public class ListStore {

    /** A followed list and the titles already seen on it. */
    public record Followed(ListInfo list, boolean autoWatchlist, Set<String> seen, LocalDateTime addedAt) {
    }

    private static final TypeReference<List<String>> KEYS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public ListStore(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<Followed> followed(String user) {
        return jdbc.sql("""
                        SELECT list_id, name, owner, mediatype, item_count, auto_watchlist, seen, added_at
                        FROM followed_list WHERE user_name = :u ORDER BY added_at""")
                .param("u", user)
                .query((rs, i) -> new Followed(new ListInfo(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), 0, null), rs.getInt(6) == 1, new LinkedHashSet<>(json.readValue(rs.getString(7), KEYS)),
                        LocalDateTime.parse(rs.getString(8))))
                .list();
    }

    public Optional<Followed> find(String user, int listId) {
        return followed(user).stream().filter(f -> f.list().id() == listId).findFirst();
    }

    /** Every user who follows a list that adds to the watchlist. */
    public List<String> usersWithAutoLists() {
        return jdbc.sql("SELECT DISTINCT user_name FROM followed_list WHERE auto_watchlist = 1").query(String.class).list();
    }

    public void follow(String user, ListInfo list, boolean autoWatchlist, Set<String> seen, LocalDateTime at) {
        jdbc.sql("""
                        INSERT INTO followed_list (user_name, list_id, name, owner, mediatype, item_count, auto_watchlist, seen, added_at)
                        VALUES (:u, :id, :name, :owner, :type, :items, :auto, :seen, :at)
                        ON CONFLICT (user_name, list_id) DO UPDATE SET name = excluded.name, owner = excluded.owner,
                          mediatype = excluded.mediatype, item_count = excluded.item_count,
                          auto_watchlist = excluded.auto_watchlist, seen = excluded.seen""")
                .param("u", user).param("id", list.id()).param("name", list.name()).param("owner", list.owner())
                .param("type", list.mediatype()).param("items", list.items()).param("auto", autoWatchlist ? 1 : 0)
                .param("seen", json.writeValueAsString(List.copyOf(seen))).param("at", at.toString())
                .update();
    }

    public void update(String user, int listId, boolean autoWatchlist, Set<String> seen) {
        jdbc.sql("UPDATE followed_list SET auto_watchlist = :auto, seen = :seen WHERE user_name = :u AND list_id = :id")
                .param("auto", autoWatchlist ? 1 : 0).param("seen", json.writeValueAsString(List.copyOf(seen)))
                .param("u", user).param("id", listId).update();
    }

    public boolean unfollow(String user, int listId) {
        return jdbc.sql("DELETE FROM followed_list WHERE user_name = :u AND list_id = :id")
                .param("u", user).param("id", listId).update() > 0;
    }
}
