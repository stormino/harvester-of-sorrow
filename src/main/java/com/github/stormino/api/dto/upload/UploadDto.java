package com.github.stormino.api.dto.upload;

import com.github.stormino.service.upload.UploadService;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

@Schema(description = "An uploaded file, or a file in the drop folder, waiting to be placed in the library")
public record UploadDto(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Upload id, or the path in the drop folder") String id,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Pass to POST /links/resolve(-batch) and as fileUrl to POST /links/downloads (provider \"upload\")")
        String url,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UploadService.Origin origin,
        @Schema(description = "Who uploaded it; empty for drop-folder files") String user,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String fileName,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Folders inside the drop folder") List<String> folders,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Bytes") long size,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Bytes received so far") long received,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean complete,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt,
        @Schema(description = "The task placing it, once queued") String taskId,
        @Schema(description = "That task's status") String taskStatus,
        @Schema(description = "Why a one-shot upload (identity in Upload-Metadata) was not queued") String error
) {
    public static UploadDto of(UploadService.Pending p) {
        return new UploadDto(p.id(), p.url(), p.origin(), p.user(), p.fileName(), p.folders(), p.size(), p.received(),
                p.complete(), p.createdAt(), p.updatedAt(), p.task() != null ? p.task().getId() : null,
                p.task() != null ? p.task().getStatus().name() : null, p.error());
    }
}
