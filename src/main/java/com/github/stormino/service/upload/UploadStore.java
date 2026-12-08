package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Uploads on disk, one folder each under {@code <upload path>/files/<id>}: {@code info.json} (who,
 * file name, size, metadata) and {@code data} (the bytes received so far, so the offset is its size).
 * Nothing is kept in the database: a restart loses nothing, and deleting the folder deletes the upload.
 */
@Slf4j
@Component
public class UploadStore {

    private static final Pattern ID = Pattern.compile("[0-9a-f]{32}");
    private static final String INFO = "info.json";
    private static final String DATA = "data";
    private static final int BUFFER = 1 << 20;

    private final AppProperties properties;
    private final ObjectMapper json;
    private final Clock clock;
    private final Map<String, ReentrantLock> writing = new ConcurrentHashMap<>();

    @Autowired
    public UploadStore(AppProperties properties, ObjectMapper json) {
        this(properties, json, Clock.systemUTC());
    }

    UploadStore(AppProperties properties, ObjectMapper json, Clock clock) {
        this.properties = properties;
        this.json = json;
        this.clock = clock;
    }

    /** What info.json holds. */
    record Info(String id, String user, String fileName, long length, Map<String, String> metadata,
                Instant createdAt) {
    }

    /** The upload's offset is not where the client thinks it is (tus: 409). */
    public static class OffsetMismatchException extends UploadException {
        public OffsetMismatchException(long expected) {
            super("Upload-Offset must be " + expected);
        }
    }

    /** Not enough free disk for the announced size (tus: 507 / 413). */
    public static class NoSpaceException extends UploadException {
        public NoSpaceException(String message) {
            super(message);
        }
    }

    /** Another request is writing this upload right now (409). */
    public static class BusyException extends UploadException {
        public BusyException() {
            super("This upload is receiving data in another request");
        }
    }

    /** Largest upload accepted, in bytes. */
    public long maxSize() {
        return properties.getUpload().getMaxSize().toBytes();
    }

    public Path root() {
        return Paths.get(properties.getUpload().getPath());
    }

    Path filesDir() {
        return root().resolve("files");
    }

    /**
     * Starts an upload of {@code length} bytes.
     *
     * @throws UploadException   for a bad name or size
     * @throws NoSpaceException  when the disk cannot hold it (counting what running uploads still need)
     */
    public Upload create(String user, String fileName, long length, Map<String, String> metadata) throws IOException {
        String name = cleanFileName(fileName);
        long max = maxSize();
        if (length < 0) {
            throw new UploadException("Upload-Length must not be negative");
        }
        if (length > max) {
            throw new NoSpaceException("The file is larger than the " + (max >> 30) + " GB uploads may be");
        }
        Files.createDirectories(filesDir());
        long pending = list().stream().filter(u -> !u.complete()).mapToLong(u -> u.length() - u.offset()).sum();
        long free = Files.getFileStore(filesDir()).getUsableSpace() - pending;
        if (length > free) {
            throw new NoSpaceException("Not enough free space for " + name + " (" + (Math.max(free, 0) >> 20)
                    + " MB available)");
        }
        String id = UUID.randomUUID().toString().replace("-", "");
        Path dir = filesDir().resolve(id);
        Files.createDirectories(dir);
        Files.createFile(dir.resolve(DATA));
        Info info = new Info(id, user, name, length, metadata, clock.instant());
        json.writeValue(dir.resolve(INFO).toFile(), info);
        log.info("Upload {} created by {}: {} ({} bytes)", id, user, name, length);
        return toUpload(info, dir);
    }

    public Optional<Upload> find(String id) {
        if (id == null || !ID.matcher(id).matches()) {
            return Optional.empty();
        }
        Path dir = filesDir().resolve(id);
        try {
            return Optional.of(toUpload(json.readValue(dir.resolve(INFO).toFile(), Info.class), dir));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** Every readable upload, oldest first. */
    public List<Upload> list() {
        if (!Files.isDirectory(filesDir())) {
            return List.of();
        }
        List<Upload> out = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(filesDir())) {
            dirs.map(d -> d.getFileName().toString()).forEach(id -> find(id).ifPresent(out::add));
        } catch (IOException e) {
            log.warn("Cannot list uploads: {}", e.getMessage());
        }
        out.sort(Comparator.comparing(Upload::createdAt));
        return out;
    }

    /**
     * Appends what {@code in} delivers to the upload, starting at {@code offset}. Bytes received before
     * the client disconnects are kept, so it can resume from there.
     *
     * @return the upload after writing
     * @throws OffsetMismatchException when {@code offset} is not the upload's current offset
     * @throws UploadException         when more bytes arrive than the upload's length
     */
    public Upload append(String id, long offset, InputStream in) throws IOException {
        ReentrantLock lock = writing.computeIfAbsent(id, k -> new ReentrantLock());
        if (!lock.tryLock()) {
            throw new BusyException();
        }
        try {
            Upload upload = find(id).orElseThrow(() -> new UploadException("Unknown upload: " + id));
            if (offset != upload.offset()) {
                throw new OffsetMismatchException(upload.offset());
            }
            Path data = dataPath(id);
            long remaining = upload.length() - upload.offset();
            try (FileChannel ch = FileChannel.open(data, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
                 OutputStream out = Channels.newOutputStream(ch)) {
                byte[] buf = new byte[BUFFER];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (n > remaining) {
                        out.write(buf, 0, (int) remaining);
                        throw new UploadException("More data than Upload-Length");
                    }
                    out.write(buf, 0, n);
                    remaining -= n;
                }
            }
            return find(id).orElseThrow();
        } finally {
            lock.unlock();
            writing.remove(id, lock);
        }
    }

    public Path dataPath(String id) {
        return filesDir().resolve(id).resolve(DATA);
    }

    /** Deletes the upload and whatever it received. */
    public boolean delete(String id) {
        if (find(id).isEmpty()) {
            return false;
        }
        Path dir = filesDir().resolve(id);
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    log.debug("Cannot delete {}: {}", p, e.getMessage());
                }
            });
        } catch (IOException e) {
            log.warn("Cannot delete upload {}: {}", id, e.getMessage());
        }
        log.info("Upload {} deleted", id);
        return true;
    }

    private Upload toUpload(Info info, Path dir) throws IOException {
        Path data = dir.resolve(DATA);
        long size;
        Instant updated;
        try {
            size = Files.size(data);
            updated = Files.getLastModifiedTime(data).toInstant();
        } catch (NoSuchFileException e) {
            size = 0;
            updated = info.createdAt();
        }
        return new Upload(info.id(), info.user(), info.fileName(), info.length(), size, info.metadata(),
                info.createdAt(), updated);
    }

    /** The name without folders; refuses names that are empty or could escape a folder. */
    static String cleanFileName(String fileName) {
        if (fileName == null) {
            throw new UploadException("The file name is missing (Upload-Metadata filename)");
        }
        String name = fileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).strip();
        if (name.isEmpty() || name.equals(".") || name.equals("..") || name.chars().anyMatch(c -> c < 32)) {
            throw new UploadException("Invalid file name: " + fileName);
        }
        return name;
    }
}
