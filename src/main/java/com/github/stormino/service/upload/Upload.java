package com.github.stormino.service.upload;

import java.time.Instant;
import java.util.Map;

/**
 * A file being uploaded, or uploaded and waiting to be placed.
 *
 * @param id        random id, also the folder name under the upload path
 * @param user      who uploaded it (Authelia's Remote-User, or "default")
 * @param fileName  original file name, without folders
 * @param length    size announced by the client, or -1 while it is deferred
 * @param offset    bytes received so far
 * @param metadata  tus Upload-Metadata (decoded): the file name and, for one-shot uploads, what it is
 * @param createdAt when the upload was created
 * @param updatedAt when the last bytes arrived
 */
public record Upload(String id, String user, String fileName, long length, long offset, Map<String, String> metadata,
                     Instant createdAt, Instant updatedAt) {

    public Upload {
        Map<String, String> m = new java.util.HashMap<>();
        if (metadata != null) {
            metadata.forEach((k, v) -> {
                if (k != null) {
                    m.put(k, v == null ? "" : v);
                }
            });
        }
        metadata = Map.copyOf(m);
    }

    /** All bytes are in ({@code length} is -1 while a client defers it). */
    public boolean complete() {
        return length >= 0 && offset >= length;
    }

    /** The provider URL of this upload ({@code upload:<id>}). */
    public String url() {
        return UploadLinkProvider.UPLOAD_SCHEME + id;
    }
}
