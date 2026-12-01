package com.github.stormino.service.suggest;

import com.github.stormino.model.DownloadTask.ContentType;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** What the "For you" tab shows: rows of titles, each with why it is there. */
@Schema(name = "Suggestions")
public record Suggestions(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant computedAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "How many titles of each kind the suggestions are based on: watched, favourite, watchlist, opened, library, liked, seen, dismissed")
        Map<String, Integer> basedOn,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Row> rows) {

    /**
     * @param kind TOP, BECAUSE, CRITICS, PERSON, COLLECTION, THEME, GEMS, BUBBLE, SOON
     */
    @Schema(name = "SuggestionRow")
    public record Row(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) String id, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String kind, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title, String subtitle,
                      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Item> items) {
    }

    /**
     * @param reason    one line: why this title ("Because you watched Slow Horses")
     * @param tags      short facts: genre, language when not English, "Hidden gem"
     * @param onVixSrc  VixSrc's catalogue has it (downloadable right away)
     * @param liked     the user said "more like this"
     */
    @Schema(name = "SuggestionItem")
    public record Item(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) String titleKey, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ContentType contentType, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int tmdbId,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title, String originalTitle, Integer year, String releaseDate, String overview,
                       String posterUrl,
                       @Schema(description = "A wide still (w1280), for the featured title") String backdropUrl,
                       Double rating, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int votes, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String reason,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> tags, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean onVixSrc, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean liked) {

        Item withLiked(boolean value) {
            return new Item(titleKey, contentType, tmdbId, title, originalTitle, year, releaseDate, overview, posterUrl,
                    backdropUrl, rating, votes, reason, tags, onVixSrc, value);
        }
    }
}
