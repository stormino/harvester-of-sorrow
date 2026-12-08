package com.github.stormino.api;

import com.github.stormino.api.dto.TaskDto;
import com.github.stormino.api.dto.link.LinkResolutionDto;
import com.github.stormino.api.dto.upload.UploadDto;
import com.github.stormino.model.DownloadStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Uploads API v1 (tus)")
class UploadsApiIT extends AbstractApiIT {

    private static final ParameterizedTypeReference<List<TaskDto>> TASKS = new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<List<UploadDto>> UPLOADS = new ParameterizedTypeReference<>() {};

    private String create(long length, Map<String, String> metadata) {
        HttpHeaders h = new HttpHeaders();
        h.set("Tus-Resumable", "1.0.0");
        h.set("Upload-Length", String.valueOf(length));
        h.set("Upload-Metadata", metadata.entrySet().stream()
                .map(e -> e.getKey() + " " + Base64.getEncoder().encodeToString(e.getValue().getBytes(StandardCharsets.UTF_8)))
                .collect(Collectors.joining(",")));
        ResponseEntity<Void> resp = rest.exchange("/api/v1/uploads", HttpMethod.POST, new HttpEntity<>(h), Void.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resp.getHeaders().getFirst("Tus-Resumable")).isEqualTo("1.0.0");
        return resp.getHeaders().getLocation().toString();
    }

    private ResponseEntity<Void> patch(String location, long offset, String data) {
        HttpHeaders h = new HttpHeaders();
        h.set("Tus-Resumable", "1.0.0");
        h.set("Upload-Offset", String.valueOf(offset));
        h.set(HttpHeaders.CONTENT_TYPE, "application/offset+octet-stream");
        return rest.exchange(location, HttpMethod.PATCH, new HttpEntity<>(data.getBytes(StandardCharsets.UTF_8), h), Void.class);
    }

    private static HttpEntity<Void> tus() {
        HttpHeaders h = new HttpHeaders();
        h.set("Tus-Resumable", "1.0.0");
        return new HttpEntity<>(h);
    }

    private long headOffset(String location) {
        ResponseEntity<Void> resp = rest.exchange(location, HttpMethod.HEAD, tus(), Void.class);
        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        return Long.parseLong(resp.getHeaders().getFirst("Upload-Offset"));
    }

    private TaskDto awaitDone(String taskId) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            TaskDto t = rest.getForObject("/api/v1/downloads/" + taskId, TaskDto.class);
            if (t.status() == DownloadStatus.COMPLETED || t.status() == DownloadStatus.FAILED) {
                return t;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("task " + taskId + " did not finish");
    }

    @Test
    @DisplayName("OPTIONS advertises tus 1.0.0 with creation and termination")
    void options() {
        ResponseEntity<Void> resp = rest.exchange("/api/v1/uploads", HttpMethod.OPTIONS, null, Void.class);
        assertThat(resp.getHeaders().getFirst("Tus-Version")).isEqualTo("1.0.0");
        assertThat(resp.getHeaders().getFirst("Tus-Extension")).contains("creation", "termination");
    }

    @Test
    @DisplayName("upload in chunks, review, queue: the file lands in the library")
    void uploadReviewQueue() throws Exception {
        String location = create(10, Map.of("filename", "Heat.1995.1080p.mkv"));
        assertThat(headOffset(location)).isZero();
        assertThat(patch(location, 0, "012345").getHeaders().getFirst("Upload-Offset")).isEqualTo("6");
        assertThat(patch(location, 2, "xx").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(patch(location, 6, "6789").getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(headOffset(location)).isEqualTo(10);

        String id = location.substring(location.lastIndexOf('/') + 1);
        List<UploadDto> list = rest.exchange("/api/v1/uploads", HttpMethod.GET, null, UPLOADS).getBody();
        UploadDto upload = list.stream().filter(u -> u.id().equals(id)).findFirst().orElseThrow();
        assertThat(upload.complete()).isTrue();
        assertThat(upload.url()).isEqualTo("upload:" + id);

        LinkResolutionDto res = rest.postForObject("/api/v1/links/resolve",
                json("{\"url\":\"" + upload.url() + "\"}"), LinkResolutionDto.class);
        assertThat(res.provider()).isEqualTo("upload");
        assertThat(res.files().get(0).guess().title()).isEqualTo("Heat");

        ResponseEntity<List<TaskDto>> queued = rest.exchange("/api/v1/links/downloads", HttpMethod.POST, json("""
                {"provider":"upload","url":"%s","items":[{"fileUrl":"%s","fileName":"Heat.1995.1080p.mkv","size":10,
                 "contentType":"MOVIE","title":"Heat","year":1995}]}""".formatted(upload.url(), upload.url())), TASKS);
        assertThat(queued.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        TaskDto done = awaitDone(queued.getBody().get(0).id());
        assertThat(done.status()).as(done.errorMessage()).isEqualTo(DownloadStatus.COMPLETED);
        assertThat(Files.readString(Paths.get(done.outputPath()))).isEqualTo("0123456789");
        assertThat(rest.exchange(location, HttpMethod.HEAD, tus(), Void.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    @DisplayName("one-shot: the identity in Upload-Metadata queues it, with its subtitle")
    void oneShotWithSubtitle() throws Exception {
        String sub = create(5, Map.of("filename", "Ronin.ita.srt"));
        patch(sub, 0, "ciao!");
        String subId = sub.substring(sub.lastIndexOf('/') + 1);

        String video = create(4, Map.of("filename", "Ronin.1998.mkv", "type", "movie", "title", "Ronin",
                "year", "1998", "subtitles", subId));
        ResponseEntity<Void> last = patch(video, 0, "film");
        String taskId = last.getHeaders().getFirst("HoS-Task-Id");
        assertThat(taskId).as(last.getHeaders().getFirst("HoS-Queue-Error")).isNotNull();

        TaskDto done = awaitDone(taskId);
        assertThat(done.status()).as(done.errorMessage()).isEqualTo(DownloadStatus.COMPLETED);
        Path placed = Paths.get(done.outputPath());
        assertThat(Files.readString(placed)).isEqualTo("film");
        String base = placed.getFileName().toString().replaceAll("\\.mkv$", "");
        assertThat(Files.readString(placed.resolveSibling(base + ".ita.srt"))).isEqualTo("ciao!");
    }

    @Test
    @DisplayName("one-shot with a bad identity waits for review and says why")
    void oneShotError() {
        String video = create(1, Map.of("filename", "x.mkv", "type", "tv", "title", "Show"));
        ResponseEntity<Void> last = patch(video, 0, "x");
        assertThat(last.getHeaders().getFirst("HoS-Queue-Error")).contains("Season and episode");
        String id = video.substring(video.lastIndexOf('/') + 1);
        UploadDto dto = rest.getForObject("/api/v1/uploads/" + id, UploadDto.class);
        assertThat(dto.error()).contains("Season and episode");
        assertThat(rest.exchange(video, HttpMethod.DELETE, tus(), Void.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    }

    @Test
    @DisplayName("bad requests: no length, wrong content type, too big")
    void badRequests() {
        HttpHeaders h = new HttpHeaders();
        h.set("Tus-Resumable", "1.0.0");
        h.set("Upload-Metadata", "filename " + Base64.getEncoder().encodeToString("a.mkv".getBytes()));
        assertThat(rest.exchange("/api/v1/uploads", HttpMethod.POST, new HttpEntity<>(h), Void.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        h.set("Upload-Length", String.valueOf(1L << 50));
        assertThat(rest.exchange("/api/v1/uploads", HttpMethod.POST, new HttpEntity<>(h), Void.class).getStatusCode())
                .isEqualTo(HttpStatus.CONTENT_TOO_LARGE);

        String location = create(3, Map.of("filename", "a.mkv"));
        HttpHeaders p = new HttpHeaders();
        p.set("Upload-Offset", "0");
        p.set("Tus-Resumable", "1.0.0");
        p.set(HttpHeaders.CONTENT_TYPE, "application/json");
        assertThat(rest.exchange(location, HttpMethod.PATCH, new HttpEntity<>("{}", p), Void.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_ACCEPTABLE);
    }

    @Test
    @DisplayName("the official tus Java client uploads in small requests and resumes after an interruption")
    void tusJavaClient() throws Exception {
        byte[] data = new byte[100_000];
        new java.util.Random(7).nextBytes(data);
        io.tus.java.client.TusClient client = new io.tus.java.client.TusClient();
        client.setUploadCreationURL(java.net.URI.create(rest.getRootUri() + "/api/v1/uploads").toURL());
        client.enableResuming(new io.tus.java.client.TusURLMemoryStore());

        io.tus.java.client.TusUpload upload = new io.tus.java.client.TusUpload();
        upload.setInputStream(new java.io.ByteArrayInputStream(data));
        upload.setSize(data.length);
        upload.setFingerprint("heat-test");
        upload.setMetadata(Map.of("filename", "Heat.1995.mkv"));

        io.tus.java.client.TusUploader first = client.resumeOrCreateUpload(upload);
        first.setChunkSize(10_000);
        first.setRequestPayloadSize(30_000);
        while (first.getOffset() < 40_000 && first.uploadChunk() > -1) {
            // send a part only, then "lose the connection"
        }
        first.finish();
        String location = first.getUploadURL().getPath();
        long sent = headOffset(location);
        assertThat(sent).isBetween(1L, (long) data.length - 1);

        upload.setInputStream(new java.io.ByteArrayInputStream(data));
        io.tus.java.client.TusUploader resumed = client.resumeOrCreateUpload(upload);
        assertThat(resumed.getOffset()).isEqualTo(sent);
        resumed.setRequestPayloadSize(30_000);
        while (resumed.uploadChunk() > -1) {
            // rest of the file
        }
        resumed.finish();

        String id = location.substring(location.lastIndexOf('/') + 1);
        UploadDto dto = rest.getForObject("/api/v1/uploads/" + id, UploadDto.class);
        assertThat(dto.complete()).isTrue();
        assertThat(dto.received()).isEqualTo(data.length);
        assertThat(dto.fileName()).isEqualTo("Heat.1995.mkv");
    }
}
