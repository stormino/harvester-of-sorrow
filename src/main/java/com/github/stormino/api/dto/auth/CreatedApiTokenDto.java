package com.github.stormino.api.dto.auth;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "A new API token: copy it now, it is not shown again")
public record CreatedApiTokenDto(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ApiTokenDto info,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Send as Authorization: Bearer <token>")
        String token
) {}
