package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import com.github.stormino.model.ContentMetadata;
import com.github.stormino.model.DownloadTask;
import com.github.stormino.model.source.LinkMetadata;
import com.github.stormino.service.DownloadQueueService;
import com.github.stormino.service.link.LinkFile;
import com.github.stormino.service.link.LinkMatchService;
import com.github.stormino.service.link.LinkTaskSpec;
import com.github.stormino.service.link.archive.ArchiveFormats;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What is waiting to be placed (uploads and drop-folder files, with the task that took each one),
 * one-shot uploads that say what they are, and cleanup of abandoned uploads.
 */
@Slf4j
@Service
public class UploadService {

    /** Upload-Metadata keys a one-shot upload uses to say what it is. */
    public static final String META_TYPE = "type";
    public static final String META_TMDB_ID = "tmdbId";
    public static final String META_TITLE = "title";
    public static final String META_YEAR = "year";
    public static final String META_SEASON = "season";
    public static final String META_EPISODE = "episode";
    public static final String META_EPISODE_NAME = "episodeName";
    public static final String META_SUBTITLES = "subtitles";

    private final UploadStore store;
    private final Inbox inbox;
    private final DownloadQueueService queue;
    private final LinkMatchService matcher;
    private final AppProperties properties;
    private final Clock clock;
    /** Why a one-shot upload could not be queued (until it is queued or deleted). */
    private final Map<String, String> queueErrors = new ConcurrentHashMap<>();

    @Autowired
    public UploadService(UploadStore store, Inbox inbox, DownloadQueueService queue, LinkMatchService matcher,
                         AppProperties properties) {
        this(store, inbox, queue, matcher, properties, Clock.systemUTC());
    }

    UploadService(UploadStore store, Inbox inbox, DownloadQueueService queue, LinkMatchService matcher,
                  AppProperties properties, Clock clock) {
        this.store = store;
        this.inbox = inbox;
        this.queue = queue;
        this.matcher = matcher;
        this.properties = properties;
        this.clock = clock;
    }

    public enum Origin { UPLOAD, INBOX }

    /**
     * A file waiting to be placed.
     *
     * @param id     upload id, or the drop-folder path
     * @param url    what to pass to the link endpoints ({@code upload:<id>} / {@code inbox:<path>})
     * @param task   the task that will place it, once queued
     * @param error  why a one-shot upload was not queued
     */
    public record Pending(String id, String url, Origin origin, String user, String fileName, List<String> folders,
                          long size, long received, Instant createdAt, Instant updatedAt, DownloadTask task,
                          String error) {
        public boolean complete() {
            return received >= size;
        }
    }

    /** The user's uploads and everything in the drop folder, oldest first. */
    public List<Pending> list(String user) {
        Map<String, DownloadTask> tasks = tasksByUrl();
        List<Pending> out = new ArrayList<>();
        for (Upload u : store.list()) {
            if (user == null || user.equals(u.user())) {
                out.add(toPending(u, tasks));
            }
        }
        for (Inbox.InboxFile f : inbox.list()) {
            out.add(new Pending(f.path(), f.url(), Origin.INBOX, null, f.fileName(), f.folders(), f.size(), f.size(),
                    f.modified(), f.modified(), tasks.get(f.url()), null));
        }
        return out;
    }

    public Optional<Pending> find(String id) {
        return store.find(id).map(u -> toPending(u, tasksByUrl()));
    }

    /** The task holding {@code url} (queued, running, or failed and kept for a retry). */
    public Optional<DownloadTask> taskOf(String url) {
        return Optional.ofNullable(tasksByUrl().get(url));
    }

    /** Deletes an upload nobody queued. */
    public boolean delete(String id) {
        queueErrors.remove(id);
        return store.delete(id);
    }

    private Pending toPending(Upload u, Map<String, DownloadTask> tasks) {
        return new Pending(u.id(), u.url(), Origin.UPLOAD, u.user(), u.fileName(), List.of(), u.length(), u.offset(),
                u.createdAt(), u.updatedAt(), tasks.get(u.url()), queueErrors.get(u.id()));
    }

    /** Upload / drop-folder URL to the task that holds it (as its file or one of its subtitles). */
    private Map<String, DownloadTask> tasksByUrl() {
        Map<String, DownloadTask> map = new HashMap<>();
        for (DownloadTask t : queue.getAllTasks()) {
            if (t.getSourceMetadata() instanceof LinkMetadata m && UploadLinkProvider.ID.equals(m.providerId())) {
                map.put(m.fileUrl(), t);
                if (m.subtitles() != null) {
                    m.subtitles().forEach(s -> map.put(s.url(), t));
                }
            }
        }
        return map;
    }

    /** Whether the upload's metadata says what it is, so it is queued as soon as it is complete. */
    public static boolean isOneShot(Upload u) {
        Map<String, String> m = u.metadata();
        return present(m.get(META_TMDB_ID)) || present(m.get(META_TITLE));
    }

    /**
     * Queues a complete one-shot upload with the identity in its metadata. On failure the reason is
     * kept (shown with the upload) and the upload waits for review instead.
     *
     * @return the task, or empty when it could not be queued
     */
    public Optional<DownloadTask> queueOneShot(Upload u) {
        if (!u.complete() || !isOneShot(u)) {
            return Optional.empty();
        }
        try {
            DownloadTask task = queue.enqueueLinks(List.of(spec(u))).get(0);
            queueErrors.remove(u.id());
            log.info("Upload {} queued as task {} ({})", u.id(), task.getId(), task.getDisplayName());
            return Optional.of(task);
        } catch (IllegalArgumentException | UploadException e) {
            queueErrors.put(u.id(), e.getMessage());
            log.warn("Upload {} not queued: {}", u.id(), e.getMessage());
            return Optional.empty();
        }
    }

    /** Why the last one-shot attempt for {@code id} failed, if it did. */
    public Optional<String> queueError(String id) {
        return Optional.ofNullable(queueErrors.get(id));
    }

    LinkTaskSpec spec(Upload u) {
        Map<String, String> m = u.metadata();
        DownloadTask.ContentType type = contentType(m.get(META_TYPE));
        Integer tmdbId = integer(m, META_TMDB_ID);
        String title = m.get(META_TITLE);
        Integer year = integer(m, META_YEAR);
        if (tmdbId != null && (!present(title) || year == null)) {
            ContentMetadata c = matcher.details(tmdbId, type)
                    .orElseThrow(() -> new UploadException("No " + type.name().toLowerCase(Locale.ROOT)
                            + " with TMDB id " + tmdbId));
            title = present(title) ? title : c.getTitle();
            year = year != null ? year : c.getYear();
        }
        if (!present(title)) {
            throw new UploadException("A title or TMDB id is required");
        }
        Integer season = integer(m, META_SEASON);
        Integer episode = integer(m, META_EPISODE);
        String episodeName = m.get(META_EPISODE_NAME);
        if (type == DownloadTask.ContentType.TV && tmdbId != null && season != null && episode != null
                && !present(episodeName)) {
            episodeName = matcher.episodeNames(tmdbId, season).get(episode);
        }
        List<LinkFile> subtitles = new ArrayList<>();
        String subs = m.get(META_SUBTITLES);
        if (present(subs)) {
            for (String id : subs.split(",")) {
                Upload s = store.find(id.strip()).filter(Upload::complete)
                        .orElseThrow(() -> new UploadException("Subtitle upload not found or not finished: " + id.strip()));
                subtitles.add(new LinkFile(s.url(), s.fileName(), s.length(), List.of()));
            }
        }
        if (ArchiveFormats.volume(u.fileName()).isPresent() && !ArchiveFormats.isArchive(u.fileName())) {
            throw new UploadException("Only the first volume of a multi-part archive can be queued on its own");
        }
        return new LinkTaskSpec(UploadLinkProvider.ID, u.url(), new LinkFile(u.url(), u.fileName(), u.length(), List.of()),
                List.of(), type, tmdbId, title, year, season, episode, episodeName, subtitles);
    }

    /**
     * Every 15 minutes: deletes unfinished uploads nobody touched for {@code UPLOAD_EXPIRY_HOURS},
     * and finished ones nobody queued for {@code UPLOAD_READY_EXPIRY_DAYS}.
     */
    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT15M")
    public void cleanup() {
        Instant now = clock.instant();
        Instant stale = now.minus(Duration.ofHours(properties.getUpload().getExpiryHours()));
        Instant unclaimed = now.minus(Duration.ofDays(properties.getUpload().getReadyExpiryDays()));
        Map<String, DownloadTask> tasks = tasksByUrl();
        for (Upload u : store.list()) {
            boolean expired = u.complete()
                    ? !tasks.containsKey(u.url()) && u.updatedAt().isBefore(unclaimed)
                    : u.updatedAt().isBefore(stale);
            if (expired) {
                log.info("Upload {} ({}) expired", u.id(), u.fileName());
                delete(u.id());
            }
        }
    }

    static DownloadTask.ContentType contentType(String value) {
        if (!present(value)) {
            return DownloadTask.ContentType.MOVIE;
        }
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "movie", "film" -> DownloadTask.ContentType.MOVIE;
            case "tv", "show", "episode", "series" -> DownloadTask.ContentType.TV;
            default -> throw new UploadException("Unknown type: " + value + " (use movie or tv)");
        };
    }

    private static Integer integer(Map<String, String> m, String key) {
        String v = m.get(key);
        if (!present(v)) {
            return null;
        }
        try {
            return Integer.valueOf(v.strip());
        } catch (NumberFormatException e) {
            throw new UploadException(key + " must be a number: " + v);
        }
    }

    private static boolean present(String s) {
        return s != null && !s.isBlank();
    }
}
