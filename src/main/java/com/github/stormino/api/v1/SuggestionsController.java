package com.github.stormino.api.v1;

import com.github.stormino.model.DownloadTask.ContentType;
import com.github.stormino.service.suggest.SuggestionService;
import com.github.stormino.service.suggest.SuggestionStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import static com.github.stormino.api.v1.WatchlistController.USER_HEADER;
import static com.github.stormino.api.v1.WatchlistController.userOf;

@RestController
@RequiredArgsConstructor
@Tag(name = "Suggestions", description = "\"For you\": titles picked from the user's library, Jellyfin, watchlist and searches")
public class SuggestionsController {

    private final SuggestionService suggestions;

    public record FeedbackRequest(@NotNull ContentType contentType, @NotNull @Positive Integer tmdbId,
                                  @NotNull SuggestionStore.Verdict verdict, @Size(max = 300) String title) {
    }

    public record SearchActivity(@NotBlank @Size(max = 200) String query) {
    }

    public record OpenActivity(@NotNull ContentType contentType, @NotNull @Positive Integer tmdbId,
                               @Size(max = 300) String title) {
    }

    @Operation(summary = "The current user's suggestions",
            description = "Opens on the last computed suggestions. The first time (or when they are older than two "
                    + "days) a run starts in the background and the status is COMPUTING: ask again in a few seconds.")
    @GetMapping("/api/v1/suggestions")
    public SuggestionService.View suggestions(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user) {
        return suggestions.view(userOf(user));
    }

    @Operation(summary = "Work out the suggestions again now (in the background)")
    @PostMapping("/api/v1/suggestions/refresh")
    public SuggestionService.View refreshSuggestions(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user) {
        return suggestions.refresh(userOf(user));
    }

    @Operation(summary = "Say what you think of a suggestion",
            description = "LIKE: more like this. DISLIKE: less like this (steers away from similar titles). "
                    + "DISMISS: not interested in this one (steers away a little). SEEN: already seen it. "
                    + "All but LIKE take it off the list at once.")
    @PostMapping("/api/v1/suggestions/feedback")
    public SuggestionService.View suggestionFeedback(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user,
                                           @Valid @RequestBody FeedbackRequest req) {
        return suggestions.feedback(userOf(user), req.contentType(), req.tmdbId(), req.verdict(), req.title());
    }

    @Operation(summary = "Take back what you said about a suggestion")
    @DeleteMapping("/api/v1/suggestions/feedback/{contentType}/{tmdbId}")
    public SuggestionService.View undoSuggestionFeedback(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user,
                                       @PathVariable ContentType contentType, @PathVariable int tmdbId) {
        return suggestions.undo(userOf(user), contentType, tmdbId);
    }

    @Operation(summary = "Record a search (a signal for suggestions)")
    @PostMapping("/api/v1/activity/search")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void recordSearch(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user,
                       @Valid @RequestBody SearchActivity req) {
        suggestions.recordSearch(userOf(user), req.query());
    }

    @Operation(summary = "Record that a title was opened (a signal for suggestions)")
    @PostMapping("/api/v1/activity/open")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void recordOpen(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user,
                     @Valid @RequestBody OpenActivity req) {
        suggestions.recordOpen(userOf(user), req.contentType(), req.tmdbId(), req.title());
    }
}
