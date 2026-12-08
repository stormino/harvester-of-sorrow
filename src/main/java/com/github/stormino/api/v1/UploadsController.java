package com.github.stormino.api.v1;

import com.github.stormino.api.ApiException;
import com.github.stormino.api.dto.upload.UploadDto;
import com.github.stormino.model.DownloadTask;
import com.github.stormino.service.upload.Upload;
import com.github.stormino.service.upload.UploadService;
import com.github.stormino.service.upload.UploadStore;
import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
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
import java.util.List;
import java.util.Optional;

/**
 * Uploads over the tus 1.0.0 resumable upload protocol (<a href="https://tus.io/protocols/resumable-upload">tus.io</a>),
 * answered by tus-java-server through {@link UploadStore}, so any tus client works and big files go up
 * in chunks small enough for proxies (Cloudflare refuses bodies over 100 MB). HoS adds a free-space
 * check, the review list, and queueing of one-shot uploads.
 */
@Slf4j
@Tag(name = "Uploads", description = "Upload files from your disk (tus resumable uploads) and the drop folder")
@RestController
@RequestMapping("/api/v1/uploads")
@RequiredArgsConstructor
public class UploadsController {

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
    public void tusOptions(HttpServletRequest request, HttpServletResponse response,
                           @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user) throws IOException {
        store.process(request, response, userOf(user));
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
    public void createUpload(HttpServletRequest request, HttpServletResponse response,
                             @Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user,
                             @RequestHeader(value = "Upload-Length", required = false) String length,
                             @RequestHeader(value = "Upload-Metadata", required = false) String metadata) throws IOException {
        long size = parseLong(length);
        if (size > 0 && size <= store.maxSize()) {
            long free = store.freeSpace();
            if (size > free) {
                throw new ApiException(HttpStatus.INSUFFICIENT_STORAGE,
                        "Not enough free space (" + (Math.max(free, 0) >> 20) + " MB available)");
            }
        }
        store.process(request, response, userOf(user));
        String location = response.getHeader(HttpHeaders.LOCATION);
        if (response.getStatus() == HttpStatus.CREATED.value() && location != null) {
            afterWrite(response, location.substring(location.lastIndexOf('/') + 1)); // creation-with-upload
        }
    }

    @Operation(summary = "Where an upload stands (tus)", description = "Upload-Offset: bytes received; resume from there.")
    @ApiResponse(responseCode = "204", description = "Upload-Offset and Upload-Length headers")
    @ApiResponse(responseCode = "404", description = "No such upload")
    @RequestMapping(value = "/{id}", method = RequestMethod.HEAD)
    public void uploadOffset(@PathVariable String id, HttpServletRequest request, HttpServletResponse response,
                             @Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user) throws IOException {
        store.process(request, response, userOf(user));
    }

    @Operation(summary = "Send bytes of an upload (tus)",
            description = "Content-Type `application/offset+octet-stream`, `Upload-Offset` = the current offset (HEAD). "
                    + "Keep chunks under 100 MB when going through Cloudflare. After the last chunk of a one-shot "
                    + "upload the response has `HoS-Task-Id` (queued) or `HoS-Queue-Error`.")
    @ApiResponse(responseCode = "204", description = "Stored; Upload-Offset is the new offset")
    @ApiResponse(responseCode = "409", description = "Upload-Offset is not the current offset")
    @ApiResponse(responseCode = "406", description = "Wrong Content-Type")
    @PatchMapping("/{id}")
    public void uploadChunk(@PathVariable String id, HttpServletRequest request, HttpServletResponse response,
                            @Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user) throws IOException {
        store.process(request, response, userOf(user));
        if (response.getStatus() == HttpStatus.NO_CONTENT.value()) {
            afterWrite(response, id);
        }
    }

    /** tus clients that cannot send PATCH (Java's HttpURLConnection) POST with X-HTTP-Method-Override: PATCH. */
    @Hidden
    @PostMapping(value = "/{id}", headers = "X-HTTP-Method-Override")
    public void uploadChunkOverride(@PathVariable String id, HttpServletRequest request, HttpServletResponse response,
                                    @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user) throws IOException {
        if ("DELETE".equalsIgnoreCase(request.getHeader("X-HTTP-Method-Override"))) {
            deleteUpload(id, request, response, user);
        } else {
            uploadChunk(id, request, response, user);
        }
    }

    @Operation(summary = "Cancel or delete an upload (tus termination)")
    @ApiResponse(responseCode = "204", description = "Deleted")
    @ApiResponse(responseCode = "404", description = "No such upload")
    @ApiResponse(responseCode = "409", description = "Already queued: cancel or clear its task instead")
    @DeleteMapping("/{id}")
    public void deleteUpload(@PathVariable String id, HttpServletRequest request, HttpServletResponse response,
                             @Parameter(hidden = true) @RequestHeader(value = WatchlistController.USER_HEADER, required = false) String user) throws IOException {
        Upload u = store.find(id).orElseThrow(() -> ApiException.notFound("Upload", id));
        Optional<DownloadTask> task = uploads.taskOf(u.url());
        if (task.isPresent()) {
            throw ApiException.conflict("Queued as task " + task.get().getId() + ": cancel or clear the task instead");
        }
        store.process(request, response, userOf(user));
        uploads.forget(id);
    }

    /** The upload just got bytes: if that completed a one-shot upload, queue it and say so. */
    private void afterWrite(HttpServletResponse response, String id) {
        store.find(id).filter(Upload::complete).ifPresent(upload -> {
            log.info("Upload {} complete: {}", id, upload.fileName());
            if (!UploadService.isOneShot(upload)) {
                return;
            }
            uploads.queueOneShot(upload).ifPresentOrElse(
                    t -> response.setHeader(TASK_HEADER, t.getId()),
                    () -> response.setHeader(QUEUE_ERROR_HEADER, uploads.queueError(id).orElse("Not queued")));
        });
    }

    private static long parseLong(String value) {
        try {
            return value == null ? -1 : Long.parseLong(value.strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String userOf(String header) {
        return header == null || header.isBlank() ? WatchlistController.DEFAULT_USER : header;
    }
}
