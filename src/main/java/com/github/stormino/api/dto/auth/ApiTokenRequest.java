package com.github.stormino.api.dto.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Create an API token")
public record ApiTokenRequest(
        @NotBlank @Size(max = 80) @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "laptop script") String name
) {}
