package com.github.stormino.service.upload;

import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.stream.Collectors;

/** Drives {@link UploadStore} with tus requests, as the controller does. */
final class TusTestSupport {

    private TusTestSupport() {
    }

    /** Creates an upload of {@code length} bytes; returns its id. */
    static String create(UploadStore store, String user, long length, Map<String, String> metadata) throws IOException {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", UploadStore.UPLOAD_URI);
        req.addHeader("Tus-Resumable", "1.0.0");
        req.addHeader("Upload-Length", String.valueOf(length));
        req.addHeader("Upload-Metadata", metadata.entrySet().stream()
                .map(e -> e.getKey() + " " + Base64.getEncoder().encodeToString(e.getValue().getBytes(StandardCharsets.UTF_8)))
                .collect(Collectors.joining(",")));
        MockHttpServletResponse res = new MockHttpServletResponse();
        store.process(req, res, user);
        if (res.getStatus() != 201) {
            throw new IllegalStateException("POST answered " + res.getStatus() + ": " + res.getErrorMessage());
        }
        String location = res.getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }

    /** Sends {@code data} at {@code offset}; returns the response. */
    static MockHttpServletResponse patch(UploadStore store, String user, String id, long offset, String data) throws IOException {
        MockHttpServletRequest req = new MockHttpServletRequest("PATCH", UploadStore.UPLOAD_URI + "/" + id);
        req.addHeader("Tus-Resumable", "1.0.0");
        req.addHeader("Upload-Offset", String.valueOf(offset));
        req.setContentType("application/offset+octet-stream");
        req.setContent(data.getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse res = new MockHttpServletResponse();
        store.process(req, res, user);
        return res;
    }

    /** A finished upload of {@code data}; returns its id. */
    static String upload(UploadStore store, String user, String fileName, String data) throws IOException {
        String id = create(store, user, data.length(), Map.of("filename", fileName));
        patch(store, user, id, 0, data);
        return id;
    }
}
