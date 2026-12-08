package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import me.desair.tus.server.TusFileUploadService;
import me.desair.tus.server.exception.TusException;
import me.desair.tus.server.exception.UploadAlreadyLockedException;
import me.desair.tus.server.upload.UploadInfo;
import me.desair.tus.server.upload.UploadLock;
import me.desair.tus.server.upload.UuidUploadIdFactory;
import me.desair.tus.server.upload.disk.DiskLockingService;
import me.desair.tus.server.upload.disk.DiskStorageService;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Uploads, handled by <a href="https://github.com/tomdesair/tus-java-server">tus-java-server</a>
 * (tus 1.0.0: core, creation, creation-with-upload, checksum, termination, expiration). Its disk
 * storage lives under {@code <upload path>/tus}: {@code uploads/<id>/info} and {@code uploads/<id>/data}.
 * Nothing is kept in the database. The owner of an upload is the HoS user who created it; only they
 * can send bytes to it or delete it through tus.
 *
 * <p>HoS never reads an upload's {@code info} file the way the library does. The library reads it under a
 * shared file lock and writes it by truncating the file first and only then taking an exclusive lock.
 * File locks are per JVM, so a read of ours during a chunk made that lock fail with
 * {@code OverlappingFileLockException} after the truncation: the info was left empty and the upload was
 * lost (the browser started over). So {@link #find} reads without any lock and, when it races a write,
 * returns the last good read; deleting and cleaning up take the library's per-upload lock first.
 */
@Slf4j
@Component
public class UploadStore {

    /** Where the tus endpoint is mounted (UploadsController). */
    public static final String UPLOAD_URI = "/api/v1/uploads";
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final AppProperties properties;
    /** UploadInfo and what it holds: nothing else is deserialized from the info files. */
    private static final ObjectInputFilter INFO_FILTER =
            ObjectInputFilter.Config.createFilter("me.desair.tus.server.**;java.lang.*;java.util.*;!*");

    private final DiskLockingService locks;
    private final TusFileUploadService tus;
    /** The last good read of each upload, for when a read races a write. */
    private final Map<String, Upload> lastRead = new ConcurrentHashMap<>();

    public UploadStore(AppProperties properties) {
        this.properties = properties;
        String dir = tusDir().toString();
        UuidUploadIdFactory ids = new UuidUploadIdFactory();
        DiskStorageService storage = new DiskStorageService(ids, dir);
        this.locks = new DiskLockingService(ids, dir);
        this.tus = new TusFileUploadService()
                .withUploadUri(UPLOAD_URI)
                .withUploadStorageService(storage)
                .withUploadLockingService(locks)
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

    /** An upload as last written; while a chunk is being written, possibly a moment old. */
    public Optional<Upload> find(String id) {
        if (id == null || !ID.matcher(id).matches()) {
            return Optional.empty();
        }
        Optional<Upload> read = readInfo(id).map(this::toUpload);
        if (read.isPresent()) {
            lastRead.put(id, read.get());
            return read;
        }
        if (!Files.isDirectory(uploadDir(id))) {
            lastRead.remove(id);
            return Optional.empty();
        }
        return Optional.ofNullable(lastRead.get(id));
    }

    /** The info file, read with no file lock (see the class comment); empty when missing or mid-write. */
    Optional<UploadInfo> readInfo(String id) {
        Path info = uploadDir(id).resolve("info");
        if (!Files.isRegularFile(info)) {
            return Optional.empty();
        }
        try (ObjectInputStream in = new ObjectInputStream(new BufferedInputStream(Files.newInputStream(info)))) {
            in.setObjectInputFilter(INFO_FILTER);
            return in.readObject() instanceof UploadInfo u ? Optional.of(u) : Optional.empty();
        } catch (IOException | ClassNotFoundException e) {
            log.debug("Cannot read upload {} now: {}", id, e.toString());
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
        return uploadDir(id).resolve("data");
    }

    private Path uploadDir(String id) {
        return tusDir().resolve("uploads").resolve(id);
    }

    /** Deletes the upload and whatever it received; false when it is not there or busy receiving. */
    public boolean delete(String id) {
        if (id == null || !ID.matcher(id).matches() || !Files.isDirectory(uploadDir(id))) {
            return false;
        }
        try (UploadLock lock = locks.lockUploadByUri(UPLOAD_URI + "/" + id)) {
            if (lock == null || !FileSystemUtils.deleteRecursively(uploadDir(id))) {
                return false;
            }
            lastRead.remove(id);
            log.info("Upload {} deleted", id);
            return true;
        } catch (UploadAlreadyLockedException e) {
            log.warn("Cannot delete upload {}: it is receiving data", id);
            return false;
        } catch (IOException | TusException e) {
            log.warn("Cannot delete upload {}: {}", id, e.getMessage());
            return false;
        }
    }

    /**
     * Deletes unfinished uploads past UPLOAD_EXPIRY_HOURS, uploads whose info is unreadable (left by a
     * failed write) once their data is that old, and stale locks. Finished uploads are not touched here:
     * UploadService keeps them for UPLOAD_READY_EXPIRY_DAYS. Not tus-java-server's own cleanup, which
     * reads the info files with a lock (see the class comment) and also drops finished uploads.
     */
    public void cleanupExpired() {
        Path uploads = tusDir().resolve("uploads");
        if (!Files.isDirectory(uploads)) {
            return;
        }
        try {
            locks.cleanupStaleLocks();
        } catch (IOException e) {
            log.warn("Upload lock cleanup failed: {}", e.getMessage());
        }
        List<String> ids;
        try (Stream<Path> dirs = Files.list(uploads)) {
            ids = dirs.map(d -> d.getFileName().toString()).filter(id -> ID.matcher(id).matches()).toList();
        } catch (IOException e) {
            log.warn("Upload cleanup failed: {}", e.getMessage());
            return;
        }
        Instant cutoff = Instant.now().minus(Duration.ofHours(properties.getUpload().getExpiryHours()));
        for (String id : ids) {
            try (UploadLock lock = locks.lockUploadByUri(UPLOAD_URI + "/" + id)) {
                Optional<UploadInfo> info = readInfo(id); // nobody writes it while we hold the lock
                boolean expired = info.isPresent()
                        ? info.get().isUploadInProgress() && info.get().isExpired()
                        : lastChange(id).isBefore(cutoff);
                if (lock != null && expired && FileSystemUtils.deleteRecursively(uploadDir(id))) {
                    lastRead.remove(id);
                    log.info("Upload {} expired{}: deleted", id, info.isPresent() ? "" : " (unreadable)");
                }
            } catch (UploadAlreadyLockedException e) {
                // receiving data: not expired
            } catch (IOException | TusException e) {
                log.warn("Cannot clean up upload {}: {}", id, e.getMessage());
            }
        }
    }

    private Instant lastChange(String id) {
        Instant last = Instant.EPOCH;
        for (Path p : List.of(uploadDir(id), uploadDir(id).resolve("info"), dataPath(id))) {
            try {
                Instant t = Files.getLastModifiedTime(p).toInstant();
                last = t.isAfter(last) ? t : last;
            } catch (IOException e) {
                // not there
            }
        }
        return last;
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
