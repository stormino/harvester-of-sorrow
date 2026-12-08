package com.github.stormino.service.upload;

/** A request about an upload that cannot be honoured (bad name, size, offset, ...). */
public class UploadException extends RuntimeException {
    public UploadException(String message) {
        super(message);
    }
}
