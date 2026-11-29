package com.github.stormino.service.suggest;

import com.github.stormino.model.DownloadTask.ContentType;

import java.util.List;

/**
 * A title as TMDB lists it (a search hit, a recommendation, a credit): enough to score it and show
 * it, without its keywords and people (see {@link TitleDetails}).
 */
public record Candidate(ContentType type, int tmdbId, String title, String originalTitle, Integer year,
                        String releaseDate, String overview, String posterUrl, String backdropUrl, double popularity,
                        double voteAverage, int voteCount, List<Integer> genreIds, String originalLanguage,
                        List<String> countries) {

    public Candidate {
        genreIds = genreIds == null ? List.of() : List.copyOf(genreIds);
        countries = countries == null ? List.of() : List.copyOf(countries);
    }

    /** "MOVIE:603", the same key the search page and the watchlist use. */
    public String key() {
        return key(type, tmdbId);
    }

    public static String key(ContentType type, int tmdbId) {
        return type + ":" + tmdbId;
    }
}
