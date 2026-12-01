package com.github.stormino.service.lists;

import io.swagger.v3.oas.annotations.media.Schema;

/** A public (or the user's own) MDBList list, as search and the top lists show it. */
@Schema(name = "MdbListInfo")
public record ListInfo(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) int id,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String name,
                       @Schema(description = "MDBList user who made it") String owner,
                       @Schema(description = "movie, show, or missing for both") String mediatype,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int items,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int likes,
                       String description) {
}
