package com.github.stormino.api.v1;

import com.github.stormino.service.lists.ListInfo;
import com.github.stormino.service.lists.ListService;
import com.github.stormino.service.suggest.Suggestions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static com.github.stormino.api.v1.WatchlistController.USER_HEADER;
import static com.github.stormino.api.v1.WatchlistController.userOf;

@RestController
@RequiredArgsConstructor
@Tag(name = "Lists", description = "MDBList lists followed in \"For you\" (needs MDBLIST_API_KEY)")
public class ListsController {

    private final ListService lists;

    public record FollowRequest(@NotNull @Positive Integer listId, boolean autoWatchlist) {
    }

    public record AutoWatchlistRequest(boolean autoWatchlist) {
    }

    @Operation(summary = "The lists the current user follows")
    @GetMapping("/api/v1/lists")
    public ListService.View followedLists(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user) {
        return lists.view(userOf(user));
    }

    @Operation(summary = "Find public MDBList lists by name",
            description = "With no query: your own MDBList lists, then the most liked public ones.")
    @GetMapping("/api/v1/lists/search")
    public List<ListInfo> searchLists(@RequestParam(required = false) String query) {
        return lists.search(query);
    }

    @Operation(summary = "Follow a list: it becomes a row in For you",
            description = "With autoWatchlist, titles added to the list from now on join the watchlist (checked daily).")
    @PostMapping("/api/v1/lists")
    public ListService.View followList(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user,
                                       @Valid @RequestBody FollowRequest req) {
        return lists.follow(userOf(user), req.listId(), req.autoWatchlist());
    }

    @Operation(summary = "Turn adding a list's new titles to the watchlist on or off")
    @PutMapping("/api/v1/lists/{listId}")
    public ListService.View setListAutoWatchlist(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user,
                                                 @PathVariable int listId, @RequestBody AutoWatchlistRequest req) {
        return lists.setAutoWatchlist(userOf(user), listId, req.autoWatchlist());
    }

    @Operation(summary = "Stop following a list")
    @DeleteMapping("/api/v1/lists/{listId}")
    public ListService.View unfollowList(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user,
                                         @PathVariable int listId) {
        return lists.unfollow(userOf(user), listId);
    }

    @Operation(summary = "A For you row per followed list (kind LIST)")
    @GetMapping("/api/v1/lists/rows")
    public List<Suggestions.Row> listRows(@Parameter(hidden = true) @RequestHeader(value = USER_HEADER, required = false) String user) {
        return lists.rows(userOf(user));
    }
}
