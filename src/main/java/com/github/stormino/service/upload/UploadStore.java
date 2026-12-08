package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import me.desair.tus.server.TusFileUploadService;
import me.desair.tus.server.exception.TusException;
import me.desair.tus.server.upload.UploadId;
import me.desair.tus.server.upload.UploadInfo;
import me.desair.tus.server.upload.UuidUploadIdFactory;
import me.desair.tus.server.upload.disk.DiskLockingService;
import me.desair.tus.server.upload.disk.DiskStorageService;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Uploads, handled by <a href="https://github.com/tomdesair/tus-java-server">tus-java-server</a>
 * (tus 1.0.0: core, creation, creation-with-upload, checksum, termination, expiration). Its disk
 * storage lives under {@code <upload path>/tus}: {@code uploads/<id>/info} and {@code uploads/<id>/data}.
 * Nothing is kept in the database. The owner of an upload is the HoS user who created it; only they
 * can send bytes to it or delete it through tus.
 */
@Slf4j
@Component
public class UploadStore {

    /** Where the tus endpoint is mounted (UploadsController). */
    public static final String UPLOAD_URI = "/api/v1/uploads";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final AppProperties properties;
    private final DiskStorageService storage;
    private final TusFileUploadService tus;

    public UploadStore(AppProperties properties) {
        this.properties = properties;
        String dir = tusDir().toString();
        UuidUploadIdFactory ids = new UuidUploadIdFactory();
        this.storage = new DiskStorageService(ids, dir);
        this.tus = new TusFileUploadService()
                .withUploadUri(UPLOAD_URI)
                .withUploadStorageService(storage)
                .withUploadLockingService(new DiskLockingService(ids, dir))
                .withMaxUploadSize(maxSize())
                .withUploadExpirationPeriod(Duration.ofHours(properties.getUpload().getExpiryHours()).toMillis())
                .disableTusExtension("concatenation")
                .disableTusExtension("cors");
    }

    /** Largest upload accepted, in bytes. */
    public long maxSize() {
        return properties.getUpload().getMaxSize().toBytes();
    }

    public Path root() {
        return Paths.get(properties.getUpload().getPath());
    }

    Path tusDir() {
        return root().resolve("tus");
    }

    /** Answers one tus request (POST, HEAD, PATCH, DELETE, OPTIONS) on behalf of {@code user}. */
    public void process(HttpServletRequest request, HttpServletResponse response, String user) throws IOException {
        Files.createDirectories(tusDir());
        tus.process(request, response, user);
    }

    /** Free bytes on the upload disk, minus what unfinished uploads still need. */
    public long freeSpace() throws IOException {
        Files.createDirectories(tusDir());
        long pending = list().stream().filter(u -> !u.complete()).mapToLong(u -> u.length() - u.offset()).sum();
        return Files.getFileStore(tusDir()).getUsableSpace() - pending;
    }

    public Optional<Upload> find(String id) {
        if (id == null || !ID.matcher(id).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(storage.getUploadInfo(new UploadId(id))).map(this::toUpload);
        } catch (IOException | RuntimeException e) {
            log.debug("Cannot read upload {}: {}", id, e.getMessage());
            return Optional.empty();
        }
    }

    /** Every readable upload, oldest first. */
    public List<Upload> list() {
        Path uploads = tusDir().resolve("uploads");
        if (!Files.isDirectory(uploads)) {
            return List.of();
        }
        List<Upload> out = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(uploads)) {
            dirs.map(d -> d.getFileName().toString()).forEach(id -> find(id).ifPresent(out::add));
        } catch (IOException e) {
            log.warn("Cannot list uploads: {}", e.getMessage());
        }
        out.sort(Comparator.comparing(Upload::createdAt));
        return out;
    }

    /** The received bytes of an upload, where tus-java-server's disk storage keeps them. */
    public Path dataPath(String id) {
        return tusDir().resolve("uploads").resolve(id).resolve("data");
    }

    /** Deletes the upload and whatever it received. */
    public boolean delete(String id) {
        if (id == null || !ID.matcher(id).matches()) {
            return false;
        }
        try {
            UploadInfo info = storage.getUploadInfo(new UploadId(id));
            if (info == null) {
                return false;
            }
            storage.terminateUpload(info);
            log.info("Upload {} deleted", id);
            return true;
        } catch (IOException | TusException e) {
            log.warn("Cannot delete upload {}: {}", id, e.getMessage());
            return false;
        }
    }

    /** Deletes unfinished uploads past UPLOAD_EXPIRY_HOURS and stale locks (tus-java-server's cleanup). */
    public void cleanupExpired() {
        try {
            if (Files.isDirectory(tusDir())) {
                tus.cleanup();
            }
        } catch (IOException e) {
            log.warn("Upload cleanup failed: {}", e.getMessage());
        }
    }

    private Upload toUpload(UploadInfo info) {
        String id = info.getId().toString();
        Instant created = info.getCreationTimestamp() != null ? Instant.ofEpochMilli(info.getCreationTimestamp()) : Instant.EPOCH;
        Instant updated = created;
        try {
            updated = Files.getLastModifiedTime(dataPath(id)).toInstant();
        } catch (IOException e) {
            // no bytes yet
        }
        long length = info.getLength() != null ? info.getLength() : -1;
        long offset = info.getOffset() != null ? info.getOffset() : 0;
        return new Upload(id, info.getOwnerKey(), fileName(info), length, offset, info.getMetadata(), created, updated);
    }

    /** The client's file name without folders; the id when it is missing or unusable. */
    static String fileName(UploadInfo info) {
        String name = info.getFileName();
        if (name != null) {
            name = name.replace('\\', '/');
            name = name.substring(name.lastIndexOf('/') + 1).strip();
        }
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..") || name.chars().anyMatch(c -> c < 32)) {
            return info.getId().toString();
        }
        return name;
    }
}
