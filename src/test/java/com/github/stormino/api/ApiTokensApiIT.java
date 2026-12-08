package com.github.stormino.api;

import com.github.stormino.api.dto.SettingsDto;
import com.github.stormino.api.dto.auth.ApiTokenDto;
import com.github.stormino.api.dto.auth.CreatedApiTokenDto;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("API tokens and the API host")
class ApiTokensApiIT extends AbstractApiIT {

    private static final ParameterizedTypeReference<List<ApiTokenDto>> TOKENS = new ParameterizedTypeReference<>() {};
    private final OkHttpClient http = new OkHttpClient();

    private HttpEntity<String> asUser(String user, String body) {
        HttpHeaders h = new HttpHeaders();
        h.set("Remote-User", user);
        h.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, h);
    }

    /** A request to the API host (api.hos.test in the test profile). */
    private Response onApiHost(String path, String token, String forgedUser) throws Exception {
        Request.Builder b = new Request.Builder().url(rest.getRootUri() + path).header("Host", "api.hos.test");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (forgedUser != null) {
            b.header("Remote-User", forgedUser);
        }
        return http.newCall(b.build()).execute();
    }

    @Test
    @DisplayName("create, use on the API host as its user, revoke")
    void lifecycle() throws Exception {
        ResponseEntity<CreatedApiTokenDto> created = rest.exchange("/api/v1/tokens", HttpMethod.POST,
                asUser("anna", "{\"name\":\"laptop\"}"), CreatedApiTokenDto.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String token = created.getBody().token();
        assertThat(token).startsWith("hos_");

        List<ApiTokenDto> mine = rest.exchange("/api/v1/tokens", HttpMethod.GET, asUser("anna", null), TOKENS).getBody();
        assertThat(mine).extracting(ApiTokenDto::name).contains("laptop");
        assertThat(rest.exchange("/api/v1/tokens", HttpMethod.GET, asUser("bob", null), TOKENS).getBody())
                .extracting(ApiTokenDto::id).doesNotContain(created.getBody().info().id());

        try (Response r = onApiHost("/api/v1/uploads", null, null)) {
            assertThat(r.code()).isEqualTo(401);
        }
        try (Response r = onApiHost("/api/v1/uploads", token, "bob")) {
            assertThat(r.code()).isEqualTo(200);
        }
        try (Response r = onApiHost("/api/v1/tokens", token, null)) {
            assertThat(r.code()).as("no token management with a token").isEqualTo(403);
        }
        try (Response r = onApiHost("/", token, null)) {
            assertThat(r.code()).isEqualTo(404);
        }

        assertThat(rest.exchange("/api/v1/tokens/" + created.getBody().info().id(), HttpMethod.DELETE,
                asUser("bob", null), Void.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(rest.exchange("/api/v1/tokens/" + created.getBody().info().id(), HttpMethod.DELETE,
                asUser("anna", null), Void.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        try (Response r = onApiHost("/api/v1/uploads", token, null)) {
            assertThat(r.code()).isEqualTo(401);
        }
    }

    @Test
    @DisplayName("an upload made with a token belongs to the token's user, not to a forged Remote-User")
    void uploadsBelongToTheTokenUser() throws Exception {
        String token = rest.exchange("/api/v1/tokens", HttpMethod.POST, asUser("carla", "{\"name\":\"x\"}"),
                CreatedApiTokenDto.class).getBody().token();
        Request post = new Request.Builder().url(rest.getRootUri() + "/api/v1/uploads")
                .header("Host", "api.hos.test").header("Authorization", "Bearer " + token)
                .header("Remote-User", "mallory").header("Tus-Resumable", "1.0.0").header("Upload-Length", "3")
                .header("Upload-Metadata", "filename " + java.util.Base64.getEncoder().encodeToString("a.mkv".getBytes()))
                .post(okhttp3.RequestBody.create(new byte[0])).build();
        String location;
        try (Response r = http.newCall(post).execute()) {
            assertThat(r.code()).isEqualTo(201);
            location = r.header("Location");
        }
        String id = location.substring(location.lastIndexOf('/') + 1);
        assertThat(rest.getForObject("/api/v1/uploads/" + id, com.github.stormino.api.dto.upload.UploadDto.class).user())
                .isEqualTo("carla");
    }

    @Test
    @DisplayName("settings tell the app where the API host is")
    void settingsShowTheApiHost() {
        assertThat(rest.getForObject("/api/v1/settings", SettingsDto.class).apiHost()).isEqualTo("api.hos.test");
    }
}
