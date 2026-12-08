package com.github.stormino.api.v1;

import com.github.stormino.api.ApiException;
import com.github.stormino.api.dto.upload.UploadDto;
import com.github.stormino.model.DownloadTask;
import com.github.stormino.service.upload.Upload;
import com.github.stormino.service.upload.UploadException;
import com.github.stormino.service.upload.UploadService;
import com.github.stormino.service.upload.UploadStore;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Uploads over the tus 1.0.0 resumable upload protocol (core + creation + termination,
 * <a href="https://tus.io/protocols/resumable-upload">tus.io</a>), so any tus client works and big
 * files go up in chunks small enough for proxies (Cloudflare refuses bodies over 100 MB).
 */
@Slf4j
@Tag(name = "Uploads", description = "Upload files from your disk (tus resumable uploads) and the drop folder")
@RestController
@RequestMapping("/api/v1/uploads")
@RequiredArgsConstructor
public class UploadsController {

    static final String TUS_VERSION = "1.0.0";
    static final String OFFSET_STREAM = "application/offset+octet-stream";
    /** Sent with the last chunk of a one-shot upload: the task that will place it, or why there is none. */
    static final String TASK_HEADER = "HoS-Task-Id";
    static final String QUEUE_ERROR_HEADER = "HoS-Queue-Error";

    private final UploadStore store;
    private final UploadService uploads;

    @Operation(summary = "Uploads and drop-folder files waiting to be placed",
            description = "Your uploads (finished or not) and every file in the drop folder. Queue them with "
                    + "POST /links/resolve-batch (their `url`s) and POST /links/downloads (provider \"upload\").")
    @GetMapping
    public List<UploadDto> listUploads(@Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user) {
        return uploads.list(userOf(user)).stream().map(UploadDto::of).toList();
    }

    @Operation(summary = "One upload")
    @ApiResponse(responseCode = "404", description = "No such upload")
    @GetMapping("/{id}")
    public UploadDto getUpload(@PathVariable String id) {
        return uploads.find(id).map(UploadDto::of).orElseThrow(() -> ApiException.notFound("Upload", id));
    }

    @Hidden
    @RequestMapping(method = RequestMethod.OPTIONS)
    public ResponseEntity<Void> tusOptions() {
        return ResponseEntity.noContent()
                .header("Tus-Resumable", TUS_VERSION)
                .header("Tus-Version", TUS_VERSION)
                .header("Tus-Extension", "creation,termination")
                .header("Tus-Max-Size", String.valueOf(maxSize()))
                .build();
    }

    @Operation(summary = "Start an upload (tus creation)",
            description = """
                    Headers: `Tus-Resumable: 1.0.0`, `Upload-Length: <bytes>`, `Upload-Metadata: filename <base64>`.
                    Then send the bytes with PATCH to the returned `Location`.

                    One-shot: add what the file is to Upload-Metadata (values base64) and it is queued as soon as
                    the last byte arrives: `type` (movie | tv), `tmdbId` or `title` (+ `year`), for TV `season` and
                    `episode` (optional `episodeName`), `subtitles` (comma-separated ids of finished subtitle uploads
                    to place next to the video). Without them the upload waits for review.""")
    @ApiResponse(responseCode = "201", description = "Created; Location is the upload URL")
    @ApiResponse(responseCode = "400", description = "Missing or invalid Upload-Length / Upload-Metadata")
    @ApiResponse(responseCode = "413", description = "Larger than UPLOAD_MAX_SIZE")
    @ApiResponse(responseCode = "507", description = "Not enough free disk space")
    @PostMapping
    public ResponseEntity<Void> createUpload(
            @Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user,
            @RequestHeader(value = "Upload-Length", required = false) String length,
            @RequestHeader(value = "Upload-Metadata", required = false) String metadata) throws IOException {
        if (length == null) {
            throw ApiException.badRequest("Upload-Length is required (deferred length is not supported)");
        }
        long size;
        try {
            size = Long.parseLong(length.strip());
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("Upload-Length must be a number");
        }
        Map<String, String> meta = parseMetadata(metadata);
        Upload upload;
        try {
            upload = store.create(userOf(user), meta.get("filename"), size, meta);
        } catch (UploadStore.NoSpaceException e) {
            throw new ApiException(size > maxSize() ? HttpStatus.CONTENT_TOO_LARGE : HttpStatus.INSUFFICIENT_STORAGE,
                    e.getMessage());
        } catch (UploadException e) {
            throw ApiException.badRequest(e.getMessage());
        }
        ResponseEntity.BodyBuilder created = ResponseEntity.status(HttpStatus.CREATED)
                .header("Tus-Resumable", TUS_VERSION)
                .header(HttpHeaders.LOCATION, "/api/v1/uploads/" + upload.id());
        if (upload.complete()) {
            oneShotHeaders(created, upload); // an empty file is complete at once
        }
        return created.build();
    }

    @Operation(summary = "Where an upload stands (tus)", description = "Upload-Offset: bytes received; resume from there.")
    @ApiResponse(responseCode = "404", description = "No such upload")
    @RequestMapping(value = "/{id}", method = RequestMethod.HEAD)
    public ResponseEntity<Void> uploadOffset(@PathVariable String id) {
        Upload u = store.find(id).orElseThrow(() -> ApiException.notFound("Upload", id));
        return ResponseEntity.ok()
                .header("Tus-Resumable", TUS_VERSION)
                .header("Upload-Offset", String.valueOf(u.offset()))
                .header("Upload-Length", String.valueOf(u.length()))
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .build();
    }

    @Operation(summary = "Send bytes of an upload (tus)",
            description = "Content-Type `application/offset+octet-stream`, `Upload-Offset` = the current offset (HEAD). "
                    + "Keep chunks under 100 MB when going through Cloudflare. After the last chunk of a one-shot "
                    + "upload the response has `HoS-Task-Id` (queued) or `HoS-Queue-Error`.")
    @ApiResponse(responseCode = "204", description = "Stored; Upload-Offset is the new offset")
    @ApiResponse(responseCode = "409", description = "Upload-Offset is not the current offset, or another request is writing")
    @ApiResponse(responseCode = "415", description = "Wrong Content-Type")
    @PatchMapping("/{id}")
    public ResponseEntity<Void> uploadChunk(@PathVariable String id,
                                            @RequestHeader(value = HttpHeaders.CONTENT_TYPE, required = false) String contentType,
                                            @RequestHeader(value = "Upload-Offset", required = false) String offset,
                                            HttpServletRequest request) throws IOException {
        if (contentType == null || !contentType.toLowerCase().startsWith(OFFSET_STREAM)) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Content-Type must be " + OFFSET_STREAM);
        }
        long from;
        try {
            from = Long.parseLong(offset == null ? "" : offset.strip());
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("Upload-Offset is required");
        }
        Upload before = store.find(id).orElseThrow(() -> ApiException.notFound("Upload", id));
        if (before.complete()) {
            throw ApiException.conflict("The upload is already complete");
        }
        Upload after;
        try {
            after = store.append(id, from, request.getInputStream());
        } catch (UploadStore.OffsetMismatchException | UploadStore.BusyException e) {
            throw ApiException.conflict(e.getMessage());
        } catch (UploadException e) {
            throw ApiException.badRequest(e.getMessage());
        }
        ResponseEntity.HeadersBuilder<?> res = ResponseEntity.noContent()
                .header("Tus-Resumable", TUS_VERSION)
                .header("Upload-Offset", String.valueOf(after.offset()));
        if (after.complete()) {
            log.info("Upload {} complete: {}", id, after.fileName());
            oneShotHeaders(res, after);
        }
        return res.build();
    }

    @Operation(summary = "Cancel or delete an upload (tus termination)")
    @ApiResponse(responseCode = "204", description = "Deleted")
    @ApiResponse(responseCode = "404", description = "No such upload")
    @ApiResponse(responseCode = "409", description = "Already queued: cancel or clear its task instead")
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteUpload(@PathVariable String id) {
        Upload u = store.find(id).orElseThrow(() -> ApiException.notFound("Upload", id));
        Optional<DownloadTask> task = uploads.taskOf(u.url());
        if (task.isPresent()) {
            throw ApiException.conflict("Queued as task " + task.get().getId() + ": cancel or clear the task instead");
        }
        uploads.delete(id);
        return ResponseEntity.noContent().header("Tus-Resumable", TUS_VERSION).build();
    }

    private void oneShotHeaders(ResponseEntity.HeadersBuilder<?> res, Upload upload) {
        if (!UploadService.isOneShot(upload)) {
            return;
        }
        uploads.queueOneShot(upload).ifPresentOrElse(
                t -> res.header(TASK_HEADER, t.getId()),
                () -> res.header(QUEUE_ERROR_HEADER, uploads.queueError(upload.id()).orElse("Not queued")));
    }

    private long maxSize() {
        return store.maxSize();
    }

    /** tus Upload-Metadata: comma-separated "key base64value" pairs (the value may be absent). */
    static Map<String, String> parseMetadata(String header) {
        Map<String, String> out = new LinkedHashMap<>();
        if (header == null || header.isBlank()) {
            return out;
        }
        for (String pair : header.split(",")) {
            String p = pair.strip();
            if (p.isEmpty()) {
                continue;
            }
            int space = p.indexOf(' ');
            String key = space < 0 ? p : p.substring(0, space);
            String value = "";
            if (space >= 0) {
                try {
                    value = new String(Base64.getDecoder().decode(p.substring(space + 1).strip()), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    throw ApiException.badRequest("Upload-Metadata: " + key + " is not base64");
                }
            }
            out.put(key, value);
        }
        return out;
    }

    static String userOf(String header) {
        return header == null || header.isBlank() ? WatchlistController.DEFAULT_USER : header;
    }
}
