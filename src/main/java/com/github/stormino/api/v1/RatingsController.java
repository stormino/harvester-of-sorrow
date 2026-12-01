package com.github.stormino.api.v1;

import com.github.stormino.service.ratings.RatingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Tag(name = "Ratings", description = "Rotten Tomatoes scores (from MDBList), kept per title")
public class RatingsController {

    private final RatingService ratings;

    @Operation(summary = "Rotten Tomatoes scores of some titles",
            description = "Answers at once with the scores already known. Titles never looked up are fetched in the "
                    + "background and listed in `pending`: ask again in a few seconds.")
    @GetMapping("/api/v1/ratings")
    public RatingService.View ratings(
            @Parameter(description = "Title keys, e.g. MOVIE:603,TV:1399 (at most 200 are used)")
            @RequestParam(name = "titles", defaultValue = "") List<String> titles) {
        return ratings.lookup(titles);
    }
}
