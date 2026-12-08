package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import com.github.stormino.service.link.archive.ArchiveFormats;
import com.github.stormino.util.MediaFiles;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The drop folder ({@code INBOX_PATH}): videos, subtitles and archives copied there are offered for
 * review like uploads. A file shows up once it has not changed for a minute (it may still be
 * copying before that); hidden files and partial downloads are ignored.
 */
@Slf4j
@Component
public class Inbox {

    static final Duration SETTLE = Duration.ofMinutes(1);
    private static final int MAX_DEPTH = 6;
    private static final Set<String> PARTIAL = Set.of(".part", ".partial", ".tmp", ".crdownload", ".!qb", ".!ut",
            ".filepart", ".download");

    private final AppProperties properties;
    private final Clock clock;

    @Autowired
    public Inbox(AppProperties properties) {
        this(properties, Clock.systemUTC());
    }

    Inbox(AppProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * A file in the drop folder.
     *
     * @param path     relative to the drop folder, with "/" separators
     * @param size     bytes
     * @param modified last change
     */
    public record InboxFile(String path, long size, Instant modified) {
        public String fileName() {
            return path.substring(path.lastIndexOf('/') + 1);
        }

        /** Folders between the drop folder and the file. */
        public List<String> folders() {
            int i = path.lastIndexOf('/');
            return i < 0 ? List.of() : List.of(path.substring(0, i).split("/"));
        }

        public String url() {
            return UploadLinkProvider.INBOX_SCHEME + path;
        }
    }

    public boolean enabled() {
        return properties.getUpload().isInboxEnabled();
    }

    public Path root() {
        return Paths.get(properties.getUpload().getInboxPath());
    }

    /** Settled media files, by path. */
    public List<InboxFile> list() {
        if (!enabled() || !Files.isDirectory(root())) {
            return List.of();
        }
        Path root = root();
        Instant settled = clock.instant().minus(SETTLE);
        List<InboxFile> out = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root, MAX_DEPTH)) {
            walk.filter(p -> !p.equals(root)).forEach(p -> {
                Path rel = root.relativize(p);
                if (!wanted(rel)) {
                    return;
                }
                try {
                    BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class);
                    Instant modified = a.lastModifiedTime().toInstant();
                    if (a.isRegularFile() && modified.isBefore(settled)) {
                        out.add(new InboxFile(toSlashes(rel), a.size(), modified));
                    }
                } catch (IOException e) {
                    log.debug("Inbox: cannot read {}: {}", p, e.getMessage());
                }
            });
        } catch (IOException | java.io.UncheckedIOException e) {
            log.warn("Inbox: cannot list {}: {}", root, e.getMessage());
        }
        out.sort(Comparator.comparing(InboxFile::path));
        return out;
    }

    /** The file at {@code path} (relative), if it is a settled media file inside the drop folder. */
    public Optional<InboxFile> find(String path) {
        return resolve(path).flatMap(p -> list().stream().filter(f -> f.path().equals(path)).findFirst());
    }

    /** Absolute path of {@code path} (relative), or empty when it would leave the drop folder. */
    public Optional<Path> resolve(String path) {
        if (!enabled() || path == null || path.isBlank()) {
            return Optional.empty();
        }
        Path root = root().toAbsolutePath().normalize();
        Path p = root.resolve(path).normalize();
        return p.startsWith(root) && !p.equals(root) ? Optional.of(p) : Optional.empty();
    }

    /** After a file was moved out: removes the folders it leaves empty, up to the drop folder. */
    public void pruneEmptyFolders(Path movedFile) {
        Path root = root().toAbsolutePath().normalize();
        Path dir = movedFile.toAbsolutePath().normalize().getParent();
        while (dir != null && dir.startsWith(root) && !dir.equals(root)) {
            try (Stream<Path> s = Files.list(dir)) {
                if (s.findAny().isPresent()) {
                    return;
                }
            } catch (IOException e) {
                return;
            }
            try {
                Files.delete(dir);
            } catch (IOException e) {
                return;
            }
            dir = dir.getParent();
        }
    }

    /** Visible (no hidden segment), complete (no partial-download suffix) media files. */
    static boolean wanted(Path rel) {
        for (Path segment : rel) {
            if (segment.toString().startsWith(".")) {
                return false;
            }
        }
        String name = rel.getFileName().toString();
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith("~") || PARTIAL.stream().anyMatch(lower::endsWith)) {
            return false;
        }
        return MediaFiles.isVideo(name) || MediaFiles.isSubtitle(name) || ArchiveFormats.volume(name).isPresent();
    }

    private static String toSlashes(Path rel) {
        List<String> parts = new ArrayList<>();
        rel.forEach(s -> parts.add(s.toString()));
        return String.join("/", parts);
    }
}
