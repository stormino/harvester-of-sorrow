package com.github.stormino.service.upload;

import java.time.Instant;
import java.util.Map;

/**
 * A file being uploaded, or uploaded and waiting to be placed.
 *
 * @param id        random id, also the folder name under the upload path
 * @param user      who uploaded it (Authelia's Remote-User, or "default")
 * @param fileName  original file name, without folders
 * @param length    size announced when the upload was created
 * @param offset    bytes received so far
 * @param metadata  tus Upload-Metadata (decoded): the file name and, for one-shot uploads, what it is
 * @param createdAt when the upload was created
 * @param updatedAt when the last bytes arrived
 */
public record Upload(String id, String user, String fileName, long length, long offset, Map<String, String> metadata,
                     Instant createdAt, Instant updatedAt) {

    public Upload {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    public boolean complete() {
        return offset >= length;
    }

    /** The provider URL of this upload ({@code upload:<id>}). */
    public String url() {
        return UploadLinkProvider.UPLOAD_SCHEME + id;
    }
}
