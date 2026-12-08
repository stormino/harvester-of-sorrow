package com.github.stormino.api.dto.auth;

import com.github.stormino.service.auth.ApiTokenService;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

@Schema(description = "A personal API token (the token itself is only shown when it is created)")
public record ApiTokenDto(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "laptop script") String name,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Last characters of the token") String hint,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
        @Schema(description = "Last request made with it (to within a few minutes)") Instant lastUsedAt
) {
    public static ApiTokenDto of(ApiTokenService.TokenInfo t) {
        return new ApiTokenDto(t.id(), t.name(), t.hint(), t.createdAt(), t.lastUsedAt());
    }
}
