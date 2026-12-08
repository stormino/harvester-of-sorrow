package com.github.stormino.api.v1;

import com.github.stormino.api.ApiException;
import com.github.stormino.api.dto.auth.ApiTokenDto;
import com.github.stormino.api.dto.auth.ApiTokenRequest;
import com.github.stormino.api.dto.auth.CreatedApiTokenDto;
import com.github.stormino.service.auth.ApiTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "API tokens", description = "Personal tokens for scripts on the API host (API_HOST); managed only from the app")
@RestController
@RequestMapping("/api/v1/tokens")
@RequiredArgsConstructor
public class ApiTokensController {

    private final ApiTokenService tokens;

    @Operation(summary = "Your API tokens", description = "Use them on the API host (GET /settings: apiHost).")
    @GetMapping
    public List<ApiTokenDto> listApiTokens(
            @Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user) {
        return tokens.list(UploadsController.userOf(user)).stream().map(ApiTokenDto::of).toList();
    }

    @Operation(summary = "Create an API token", description = "The token is in the response only: copy it now.")
    @ApiResponse(responseCode = "201", description = "Created")
    @ApiResponse(responseCode = "400", description = "No name, or too many tokens")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedApiTokenDto createApiToken(
            @Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user,
            @Valid @RequestBody ApiTokenRequest req) {
        try {
            ApiTokenService.Created c = tokens.create(UploadsController.userOf(user), req.name());
            return new CreatedApiTokenDto(ApiTokenDto.of(c.info()), c.token());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest(e.getMessage());
        }
    }

    @Operation(summary = "Revoke an API token", description = "Scripts using it stop working at once.")
    @ApiResponse(responseCode = "204", description = "Revoked")
    @ApiResponse(responseCode = "404", description = "No such token of yours")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeApiToken(
            @Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user,
            @PathVariable String id) {
        if (!tokens.revoke(UploadsController.userOf(user), id)) {
            throw ApiException.notFound("API token", id);
        }
    }
}
