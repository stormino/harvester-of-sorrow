package com.github.stormino.service.about;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "What TMDB says about a title: plot, facts, people")
public record TitleAbout(
        String tagline,
        @Schema(description = "The full plot") String overview,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> genres,
        @Schema(description = "Film length, or a show's usual episode length, in minutes") Integer runtime,
        @Schema(description = "Release date (films) or first air date (shows), yyyy-MM-dd") String releaseDate,
        @Schema(description = "Shows: the last episode aired so far, yyyy-MM-dd") String lastAirDate,
        @Schema(description = "As TMDB says it: Released, Returning Series, Ended, Canceled, In Production…") String status,
        Integer seasons,
        Integer episodes,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Shows: where it airs") List<String> networks,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> countries,
        String originalTitle,
        @Schema(description = "In English, e.g. Italian") String originalLanguage,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Films: directors; shows: creators") List<String> directors,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> writers,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Main cast, in billing order") List<CastMember> cast
) {
    public record CastMember(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
            String character,
            @Schema(description = "Portrait (w185)") String photoUrl,
            @Schema(description = "Shows: episodes the actor is in") Integer episodes) {
    }
}
