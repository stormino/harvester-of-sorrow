package com.github.stormino.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

@Service
@Slf4j
public class FileCopyService {

    /**
     * Copies a file to a destination using rsync with checksum verification.
     * Writes to a hidden .tmp file first, then atomically renames.
     * Tries up to 3 times in total, waiting 5 s and then 10 s between attempts; the last
     * failure is rethrown.
     */
    @Retryable(includes = IOException.class, maxRetries = 2, delay = 5000, multiplier = 2)
    public void copyWithVerification(Path source, Path destination) throws IOException {
        Files.createDirectories(destination.getParent());
        Path tempDestination = destination.resolveSibling("." + destination.getFileName() + ".tmp");

        try {
            log.debug("Rsync-ing file to temporary destination: {}", tempDestination);

            ProcessBuilder rsyncProcess = new ProcessBuilder(
                    "rsync", "--checksum", "--whole-file", "--inplace",
                    source.toString(), tempDestination.toString()
            );
            rsyncProcess.redirectErrorStream(true);
            Process process = rsyncProcess.start();
            String rsyncOutput = new String(process.getInputStream().readAllBytes());
            int exitCode = process.waitFor();

            if (exitCode != 0) {
                throw new IOException("rsync failed with exit code " + exitCode + ": " + rsyncOutput.trim());
            }

            Files.move(tempDestination, destination, StandardCopyOption.REPLACE_EXISTING);
            long fileSize = Files.size(destination);
            log.info("Successfully copied file to destination: {} ({} bytes)", destination, fileSize);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("rsync was interrupted", e);
        } finally {
            // Clean up temp file on any failure (no-op if move already succeeded)
            try { Files.deleteIfExists(tempDestination); } catch (IOException cleanupEx) {
                log.warn("Failed to clean up temp file {}: {}", tempDestination, cleanupEx.getMessage());
            }
        }
    }

    /**
     * Moves {@code source} to {@code destination}: a rename on the same file system, otherwise a
     * verified copy followed by deleting the source.
     */
    public void move(Path source, Path destination) throws IOException {
        Files.createDirectories(destination.getParent());
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            log.info("Moved file to destination: {}", destination);
        } catch (AtomicMoveNotSupportedException e) {
            copyWithVerification(source, destination);
            Files.deleteIfExists(source);
        }
    }
}
