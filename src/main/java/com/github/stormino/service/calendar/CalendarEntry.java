package com.github.stormino.service.calendar;

import com.github.stormino.model.DownloadTask.ContentType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;

/** One day's episode or film release. */
@Schema(name = "CalendarEntry")
public record CalendarEntry(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The day, in the server's time zone") LocalDate date,
        @Schema(description = "When it airs (TVmaze), for episodes with a known time") Instant airsAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "EPISODE, DIGITAL (film out digitally) or CINEMA") String kind,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "TV:1399") String titleKey,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ContentType contentType,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int tmdbId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
        Integer season, Integer episode, String episodeName,
        String posterUrl,
        @Schema(description = "Series premiere, Season premiere, Season finale") String note,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "A monitored show: new episodes download by themselves") boolean monitored,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean onWatchlist,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The episode is already in the library") boolean inLibrary) {
}
