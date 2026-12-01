package com.github.stormino.service.ratings;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What MDBList knows about one title: scores from several sites (all 0..100, null when that site has none),
 * plus a few facts. All scores null: MDBList has nothing for it.
 */
@Schema(name = "TitleRating")
public record TitleRating(@Schema(description = "Rotten Tomatoes critics' Tomatometer, 0-100") Integer tomatometer,
                          @Schema(description = "Rotten Tomatoes audience Popcornmeter, 0-100") Integer audience,
                          @Schema(description = "IMDb rating x10 (87 = 8.7), 0-100") Integer imdb,
                          @Schema(description = "IMDb votes") Integer imdbVotes,
                          @Schema(description = "Metascore (critics), 0-100") Integer metacritic,
                          @Schema(description = "Letterboxd rating x20 (84 = 4.2/5), 0-100") Integer letterboxd,
                          @Schema(description = "MDBList's combined score, 0-100") Integer score,
                          @Schema(description = "Minimum age suggested (Common Sense Media)") Integer ageRating,
                          @Schema(description = "Awards, in words (\"Won 4 Oscars. …\")") String awards) {

    public static final TitleRating NONE = new TitleRating(null, null);

    /** Only the Rotten Tomatoes scores (tests, old rows). */
    public TitleRating(Integer tomatometer, Integer audience) {
        this(tomatometer, audience, null, null, null, null, null, null, null);
    }

    /** No score from any site. */
    public boolean empty() {
        return tomatometer == null && audience == null && imdb == null && metacritic == null && letterboxd == null
                && score == null;
    }
}
