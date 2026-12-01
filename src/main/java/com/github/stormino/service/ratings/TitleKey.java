package com.github.stormino.service.ratings;

import com.github.stormino.model.DownloadTask.ContentType;

import java.util.Optional;

/** A TMDB title, written "MOVIE:603" / "TV:1399" like everywhere else in HoS. */
public record TitleKey(ContentType type, int tmdbId) {

    public static Optional<TitleKey> parse(String s) {
        if (s == null) {
            return Optional.empty();
        }
        String[] p = s.strip().split(":", 2);
        if (p.length != 2) {
            return Optional.empty();
        }
        try {
            ContentType type = ContentType.valueOf(p[0]);
            int id = Integer.parseInt(p[1]);
            return id > 0 ? Optional.of(new TitleKey(type, id)) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    @Override
    public String toString() {
        return type + ":" + tmdbId;
    }
}
