package com.github.stormino.api.v1;

import com.github.stormino.service.calendar.CalendarService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import static com.github.stormino.api.v1.WatchlistController.USER_HEADER;
import static com.github.stormino.api.v1.WatchlistController.userOf;

@RestController
@RequiredArgsConstructor
@Tag(name = "Calendar", description = "Upcoming episodes and film releases")
public class CalendarController {

    private final CalendarService calendar;

    @Operation(summary = "Episodes and film releases from a week ago to three months ahead",
            description = "Episodes of the monitored shows and of the shows on the user's watchlist (air times from "
                    + "TVmaze), and the digital and cinema release dates of the watchlist's films.")
    @GetMapping("/api/v1/calendar")
    public CalendarService.View calendar(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user) {
        return calendar.calendar(userOf(user));
    }
}
