package com.github.stormino.service.ratings;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Rotten Tomatoes scores of one title. Both null: MDBList has none for it.
 *
 * @param tomatometer critics, 0..100
 * @param audience    the Popcornmeter (audience), 0..100
 */
@Schema(name = "TitleRating")
public record TitleRating(@Schema(description = "Critics' Tomatometer, 0-100") Integer tomatometer,
                          @Schema(description = "Audience Popcornmeter, 0-100") Integer audience) {

    public static final TitleRating NONE = new TitleRating(null, null);

    public boolean empty() {
        return tomatometer == null && audience == null;
    }
}
