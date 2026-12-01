package com.github.stormino.service.lists;

import com.github.stormino.model.DownloadTask.ContentType;

import java.util.List;

/** One title on a list. */
public record ListEntry(ContentType type, int tmdbId, String title, Integer year, String releaseDate, String posterUrl,
                        String overview, List<String> genres, String language, Double rating, int votes, Integer score) {

    public String key() {
        return type + ":" + tmdbId;
    }
}
