package com.github.stormino.service;

import com.github.stormino.config.AppProperties;
import com.github.stormino.model.ContentMetadata;
import com.github.stormino.model.DownloadStatus;
import com.github.stormino.model.DownloadTask;
import com.github.stormino.model.MonitoredShow;
import com.github.stormino.service.source.EpisodeRef;
import com.github.stormino.service.source.MediaSourceProvider;
import com.github.stormino.util.LanguageCodes;
import com.github.stormino.util.ShowDirectoryScanner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Episodes of monitored shows that are on disk without audio in the default language (Phony: downloaded in
 * English after the wait) are checked at every monitoring run; when the source gets the language, the episode is
 * downloaded again, and once that download is complete the old file goes if the new one has another name.
 */
@Slf4j
@Service
public class DubUpgradeService {

    /** One episode being watched. */
    public record Watched(String showId, int season, int episode, String path, String language, LocalDateTime firstSeen,
                          String taskId, String taskPath, int attempts, boolean gaveUp) {

        public String label() {
            return "S%02dE%02d".formatted(season, episode);
        }
    }

    /** Downloads that still came without the language before giving up. */
    static final int MAX_ATTEMPTS = 2;

    private final JdbcClient jdbc;
    private final DownloadQueueService queue;
    private final AppProperties properties;
    private final Function<Path, Optional<List<String>>> probe;
    private final Clock clock;
    private final Function<String, String> showTitle;
    private final org.springframework.context.ApplicationEventPublisher events;
    /** Probed files, by path: their size and date, and what ffprobe said. */
    private final Map<Path, Probed> probed = new ConcurrentHashMap<>();

    private record Probed(long size, long modified, List<String> languages) {
    }

    @Autowired
    public DubUpgradeService(JdbcClient jdbc, DownloadQueueService queue, AppProperties properties, AudioProbe probe,
                             com.github.stormino.persistence.MonitoredShowRepository shows,
                             org.springframework.context.ApplicationEventPublisher events) {
        this(jdbc, queue, properties, probe::languages, Clock.systemDefaultZone(),
                id -> shows.findById(id).map(com.github.stormino.persistence.MonitoredShowRecord::getTitle).orElse("A show"), events);
    }

    DubUpgradeService(JdbcClient jdbc, DownloadQueueService queue, AppProperties properties,
                      Function<Path, Optional<List<String>>> probe, Clock clock, Function<String, String> showTitle,
                      org.springframework.context.ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.queue = queue;
        this.properties = properties;
        this.probe = probe;
        this.clock = clock;
        this.showTitle = showTitle;
        this.events = events;
    }

    /**
     * Finds the show's episodes without {@code language} (files from the last {@code dubUpgradeDays}), and
     * downloads again the ones the source now has in it. Returns how many were queued.
     */
    public int check(MonitoredShow show, MediaSourceProvider provider, ContentMetadata content, Path showDir,
                     String language, List<String> languages, String quality, List<EpisodeRef> listing) {
        int days = properties.getMonitoring().getDubUpgradeDays();
        if (days <= 0 || !provider.supportedLanguages().isEmpty() && !provider.supportedLanguages().contains(language)) {
            return 0;
        }
        LocalDate today = LocalDate.now(clock);
        LocalDate oldest = today.minusDays(days);
        Map<String, Watched> watched = new ConcurrentHashMap<>();
        watching(show.getId()).forEach(w -> watched.put(w.label(), w));

        for (Path file : videoFiles(showDir)) {
            Optional<ShowDirectoryScanner.EpisodeKey> key = ShowDirectoryScanner.parseEpisode(file.getFileName().toString());
            if (key.isEmpty()) {
                continue;
            }
            String label = "S%02dE%02d".formatted(key.get().season(), key.get().episode());
            Watched w = watched.get(label);
            if (w != null && w.taskId() != null) {
                continue; // being replaced
            }
            if (modified(file).isBefore(oldest)) {
                if (w != null && w.path().equals(file.toString())) {
                    log.info("{} {}: no '{}' audio after {} days, not checking any more", show.getTitle(), label, language, days);
                    forget(w);
                }
                continue;
            }
            Optional<List<String>> langs = languagesOf(file);
            if (langs.isEmpty()) {
                continue;
            }
            boolean has = langs.get().stream().anyMatch(l -> LanguageCodes.same(l, language));
            if (has) {
                if (w != null) {
                    forget(w);
                }
            } else if (w == null) {
                Watched fresh = new Watched(show.getId(), key.get().season(), key.get().episode(), file.toString(), language,
                        LocalDateTime.now(clock), null, null, 0, false);
                save(fresh);
                watched.put(label, fresh);
                log.info("{} {} has no '{}' audio ({}): checking for it until {}", show.getTitle(), label, language,
                        langs.get(), modified(file).plusDays(days));
            } else if (!w.path().equals(file.toString()) && !Files.exists(Path.of(w.path()))) {
                save(new Watched(w.showId(), w.season(), w.episode(), file.toString(), language, w.firstSeen(), null, null, w.attempts(), false));
            }
        }

        int queued = 0;
        for (Watched w : watching(show.getId())) {
            if (w.taskId() != null) {
                reconcile(w);
                continue;
            }
            if (!Files.exists(Path.of(w.path()))) {
                forget(w); // removed by hand
                continue;
            }
            if (w.gaveUp()) {
                continue;
            }
            Optional<EpisodeRef> ref = listing.stream().filter(e -> e.season() == w.season() && e.episode() == w.episode()).findFirst();
            if (ref.isEmpty() || !hasLanguageNow(provider, content, w, language)) {
                continue;
            }
            ContentMetadata meta = ContentMetadata.builder()
                    .source(show.getSource()).sourceMetadata(ref.get().sourceMetadata()).tmdbId(show.getTmdbId())
                    .title(show.getTitle()).episodeName(ref.get().name()).year(show.getYear())
                    .season(w.season()).episode(w.episode()).build();
            DownloadTask task = queue.enqueueEpisode(meta, languages, quality);
            save(new Watched(w.showId(), w.season(), w.episode(), w.path(), w.language(), w.firstSeen(), task.getId(),
                    task.getOutputPath(), w.attempts() + 1, false));
            log.info("'{}' audio is out for {} {}: downloading it again to replace {}", language, show.getTitle(),
                    w.label(), Path.of(w.path()).getFileName());
            queued++;
        }
        return queued;
    }

    /** The episodes of a show waiting for the language ("S01E07"), for the library. */
    public List<String> waiting(String showId) {
        return watching(showId).stream().filter(w -> !w.gaveUp()).map(Watched::label).toList();
    }

    @EventListener
    public void onFinished(DownloadFinishedEvent event) {
        jdbc.sql(SELECT + " WHERE task_id = :t").param("t", event.taskId()).query(this::row).optional()
                .ifPresent(w -> finished(w, event.status(), event.outputPath()));
    }

    /** A replacing download the event was missed for (a restart, a cancel). */
    private void reconcile(Watched w) {
        Optional<DownloadTask> task = queue.getTask(w.taskId());
        if (task.isPresent() && !isFinal(task.get().getStatus())) {
            return;
        }
        finished(w, task.map(DownloadTask::getStatus).orElse(DownloadStatus.FAILED), w.taskPath());
    }

    private static boolean isFinal(DownloadStatus s) {
        return s == DownloadStatus.COMPLETED || s == DownloadStatus.FAILED || s == DownloadStatus.CANCELLED
                || s == DownloadStatus.NOT_FOUND;
    }

    synchronized void finished(Watched w, DownloadStatus status, String outputPath) {
        Path fresh = outputPath != null ? Path.of(outputPath) : null;
        if (status != DownloadStatus.COMPLETED || fresh == null || !Files.isRegularFile(fresh)) {
            log.info("Replacing {} of show {} did not work ({}): trying again at the next check", w.label(), w.showId(), status);
            save(new Watched(w.showId(), w.season(), w.episode(), w.path(), w.language(), w.firstSeen(), null, null, w.attempts(), false));
            return;
        }
        Path old = Path.of(w.path());
        boolean has = languagesOf(fresh).map(l -> l.stream().anyMatch(x -> LanguageCodes.same(x, w.language()))).orElse(false);
        if (!has) {
            if (w.attempts() >= MAX_ATTEMPTS) {
                log.warn("{}: the new download still has no '{}' audio, leaving it as it is", fresh.getFileName(), w.language());
                save(new Watched(w.showId(), w.season(), w.episode(), fresh.toString(), w.language(), w.firstSeen(), null, null,
                        w.attempts(), true));
            } else {
                save(new Watched(w.showId(), w.season(), w.episode(), fresh.toString(), w.language(), w.firstSeen(), null, null, w.attempts(), false));
            }
            deleteIfOther(old, fresh);
            return;
        }
        deleteIfOther(old, fresh);
        forget(w);
        log.info("Replaced {} with {}, now with '{}' audio", old.getFileName(), fresh.getFileName(), w.language());
        events.publishEvent(new com.github.stormino.service.notify.Notice(null, com.github.stormino.service.notify.Notice.Kind.DUB,
                showTitle.apply(w.showId()) + " " + w.label() + " now has " + LanguageCodes.displayName(w.language()) + " audio",
                "The dubbed version replaced the one you had.", null, "/library"));
    }

    /** The old file goes when the new one has another name (.mp4 then, .mkv now); the same name was overwritten. */
    private void deleteIfOther(Path old, Path fresh) {
        if (old.equals(fresh) || !Files.isRegularFile(old) || !old.getParent().equals(fresh.getParent())) {
            return;
        }
        try {
            Files.delete(old);
            probed.remove(old);
            log.info("Deleted {} (replaced by {})", old.getFileName(), fresh.getFileName());
        } catch (IOException e) {
            log.warn("Could not delete {}: {}", old, e.getMessage());
        }
    }

    private boolean hasLanguageNow(MediaSourceProvider provider, ContentMetadata content, Watched w, String language) {
        try {
            return provider.mediaInfo(content, w.season(), w.episode()).map(i -> i.hasAudio(language)).orElse(false);
        } catch (Exception e) {
            log.debug("Could not read the languages of {}: {}", w.label(), e.getMessage());
            return false;
        }
    }

    private Optional<List<String>> languagesOf(Path file) {
        try {
            long size = Files.size(file);
            long modified = Files.getLastModifiedTime(file).toMillis();
            Probed p = probed.get(file);
            if (p != null && p.size() == size && p.modified() == modified) {
                return Optional.of(p.languages());
            }
            Optional<List<String>> langs = probe.apply(file);
            langs.ifPresent(l -> probed.put(file, new Probed(size, modified, l)));
            return langs;
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private LocalDate modified(Path file) {
        try {
            return LocalDate.ofInstant(Files.getLastModifiedTime(file).toInstant(), clock.getZone());
        } catch (IOException e) {
            return LocalDate.now(clock);
        }
    }

    private static List<Path> videoFiles(Path showDir) {
        try (Stream<Path> s = Files.walk(showDir, 2)) {
            return s.filter(Files::isRegularFile).filter(p -> {
                String n = p.getFileName().toString();
                int dot = n.lastIndexOf('.');
                return !n.startsWith(".") && dot > 0
                        && ShowDirectoryScanner.VIDEO_EXTENSIONS.contains(n.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
            }).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    // ---- storage ----

    private static final String SELECT = """
            SELECT show_id, season, episode, path, language, first_seen, task_id, task_path, attempts, gave_up FROM dub_watch""";

    List<Watched> watching(String showId) {
        return new ArrayList<>(jdbc.sql(SELECT + " WHERE show_id = :s ORDER BY season, episode").param("s", showId)
                .query(this::row).list());
    }

    private Watched row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Watched(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getString(4), rs.getString(5),
                LocalDateTime.parse(rs.getString(6)), rs.getString(7), rs.getString(8), rs.getInt(9),
                rs.getInt(10) == 1);
    }

    private void save(Watched w) {
        jdbc.sql("""
                        INSERT INTO dub_watch (show_id, season, episode, path, language, first_seen, task_id, task_path, attempts, gave_up)
                        VALUES (:s, :se, :e, :p, :l, :f, :t, :tp, :a, :g)
                        ON CONFLICT (show_id, season, episode) DO UPDATE SET path = excluded.path, language = excluded.language,
                          task_id = excluded.task_id, task_path = excluded.task_path, attempts = excluded.attempts,
                          gave_up = excluded.gave_up""")
                .param("s", w.showId()).param("se", w.season()).param("e", w.episode()).param("p", w.path())
                .param("l", w.language()).param("f", w.firstSeen().toString()).param("t", w.taskId())
                .param("tp", w.taskPath()).param("a", w.attempts()).param("g", w.gaveUp() ? 1 : 0).update();
    }

    private void forget(Watched w) {
        jdbc.sql("DELETE FROM dub_watch WHERE show_id = :s AND season = :se AND episode = :e")
                .param("s", w.showId()).param("se", w.season()).param("e", w.episode()).update();
    }

    /** A monitored show is gone: nothing to watch for it. */
    public void forgetShow(String showId) {
        jdbc.sql("DELETE FROM dub_watch WHERE show_id = :s").param("s", showId).update();
    }
}
