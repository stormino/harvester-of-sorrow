package com.github.stormino.service;

import com.github.stormino.model.DownloadStatus;

/** A download ended: completed, failed or cancelled. */
public record DownloadFinishedEvent(String taskId, DownloadStatus status, String outputPath) {
}
