package com.github.stormino.service;

import com.github.stormino.config.AppProperties;
import com.github.stormino.model.ContentMetadata;
import com.github.stormino.model.DownloadStatus;
import com.github.stormino.model.DownloadTask;
import com.github.stormino.model.MediaInfo;
import com.github.stormino.model.MediaSource;
import com.github.stormino.model.MonitoredShow;
import com.github.stormino.model.source.VixSrcMetadata;
import com.github.stormino.service.source.EpisodeRef;
import com.github.stormino.service.source.MediaSourceProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Episodes downloaded without Italian are downloaded again once the source has it, and replace the old file. */
class DubUpgradeServiceTest {

    final java.util.List<Object> notices = new java.util.concurrent.CopyOnWriteArrayList<>();

    static final MediaInfo ENGLISH = new MediaInfo(List.of(new MediaInfo.Track("en", "English", false)), List.of(), List.of(720));
    static final MediaInfo ITALIAN = new MediaInfo(List.of(new MediaInfo.Track("it", "Italian", false),
            new MediaInfo.Track("en", "English", false)), List.of(), List.of(720));
    static final Instant NOW = Instant.parse("2026-12-02T03:00:00Z");

    @TempDir
    Path dir;
    Path season;
    final Map<Path, List<String>> audio = new HashMap<>();
    final MediaSourceProvider provider = mock(MediaSourceProvider.class);
    final DownloadQueueService queue = mock(DownloadQueueService.class);
    final AppProperties properties = new AppProperties();
    final MonitoredShow show = MonitoredShow.builder().id("phony").title("Phony").year(2026).tmdbId(275139)
            .source(MediaSource.VIXSRC).directoryName("Phony.2026").enabled(true).build();
    final ContentMetadata content = ContentMetadata.builder().title("Phony").tmdbId(275139).build();
    final List<EpisodeRef> listing = List.of(ep(1), ep(2), ep(7));
    DubUpgradeService service;
    DownloadTask task;

    static EpisodeRef ep(int n) {
        return new EpisodeRef(1, n, "Episode " + n, new VixSrcMetadata(275139, 1, n), null);
    }

    @BeforeEach
    void setUp() throws Exception {
        season = Files.createDirectories(dir.resolve("Phony.2026/Season 01"));
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + dir.resolve("t.db"));
        JdbcClient jdbc = JdbcClient.create(ds);
        jdbc.sql(Files.readString(Path.of("src/main/resources/db/migration/V13__dub_watch.sql"))).update();
        service = new DubUpgradeService(jdbc, queue, properties, f -> Optional.ofNullable(audio.get(f)),
                Clock.fixed(NOW, ZoneOffset.UTC), id -> "Phony", notices::add);
        when(provider.supportedLanguages()).thenReturn(Set.of("it", "en"));
        when(provider.mediaInfo(any(), eq(1), any(Integer.class))).thenReturn(Optional.of(ENGLISH));
        when(queue.enqueueEpisode(any(), anyList(), anyString())).thenAnswer(inv -> {
            ContentMetadata m = inv.getArgument(0);
            task = DownloadTask.builder().title("Phony").season(m.getSeason()).episode(m.getEpisode()).build();
            task.setOutputPath(season.resolve("Phony.-.S01E%02d.-.Episode.mkv".formatted(m.getEpisode())).toString());
            task.setStatus(DownloadStatus.QUEUED);
            return task;
        });
        when(queue.getTask(anyString())).thenAnswer(inv -> Optional.ofNullable(task));
    }

    Path file(String name, String... languages) throws Exception {
        Path f = Files.writeString(season.resolve(name), name);
        audio.put(f, List.of(languages));
        Files.setLastModifiedTime(f, FileTime.from(NOW.minus(Duration.ofDays(3))));
        return f;
    }

    int check() {
        return service.check(show, provider, content, dir.resolve("Phony.2026"), "it", List.of("it", "en"), "best", listing);
    }

    @Test
    void anEnglishEpisodeIsReplacedOnceTheItalianDubIsOut() throws Exception {
        Path old = file("Phony.-.S01E01.-.Pilot.mp4", "eng");
        file("Phony.-.S01E02.-.Two.mkv", "ita", "eng");

        assertEquals(0, check());
        assertEquals(List.of("S01E01"), service.waiting("phony"), "S01E02 has Italian");
        verify(queue, never()).enqueueEpisode(any(), anyList(), anyString());

        when(provider.mediaInfo(any(), eq(1), eq(1))).thenReturn(Optional.of(ITALIAN));
        assertEquals(1, check());
        assertEquals(0, check(), "already being replaced");
        verify(queue, times(1)).enqueueEpisode(argThat(m -> m.getEpisode() == 1), eq(List.of("it", "en")), eq("best"));

        Path fresh = file("Phony.-.S01E01.-.Episode.mkv", "ita", "eng");
        task.setStatus(DownloadStatus.COMPLETED);
        service.onFinished(new DownloadFinishedEvent(task.getId(), DownloadStatus.COMPLETED, fresh.toString()));
        assertFalse(Files.exists(old), "the .mp4 goes");
        assertEquals("Phony S01E01 now has Italian audio",
                ((com.github.stormino.service.notify.Notice) notices.getFirst()).title());
        assertTrue(Files.exists(fresh));
        assertTrue(service.waiting("phony").isEmpty());
    }

    @Test
    void aFileWithTheSameNameWasOverwrittenAndStays() throws Exception {
        file("Phony.-.S01E07.-.Episode.mkv", "eng");
        check();
        when(provider.mediaInfo(any(), eq(1), eq(7))).thenReturn(Optional.of(ITALIAN));
        check();
        Path same = file("Phony.-.S01E07.-.Episode.mkv", "ita", "eng");
        Files.setLastModifiedTime(same, FileTime.from(NOW));
        service.onFinished(new DownloadFinishedEvent(task.getId(), DownloadStatus.COMPLETED, same.toString()));
        assertTrue(Files.exists(same));
        assertTrue(service.waiting("phony").isEmpty());
    }

    @Test
    void aFailedDownloadIsTriedAgainAtTheNextCheck() throws Exception {
        Path old = file("Phony.-.S01E01.-.Pilot.mp4", "eng");
        when(provider.mediaInfo(any(), eq(1), eq(1))).thenReturn(Optional.of(ITALIAN));
        check();
        service.onFinished(new DownloadFinishedEvent(task.getId(), DownloadStatus.FAILED, null));
        assertTrue(Files.exists(old));
        task = null;
        assertEquals(1, check());
        verify(queue, times(2)).enqueueEpisode(any(), anyList(), anyString());
    }

    @Test
    void aMissedEndIsNoticedAtTheNextCheck() throws Exception {
        Path old = file("Phony.-.S01E01.-.Pilot.mp4", "eng");
        when(provider.mediaInfo(any(), eq(1), eq(1))).thenReturn(Optional.of(ITALIAN));
        check();
        file("Phony.-.S01E01.-.Episode.mkv", "ita", "eng");
        task.setStatus(DownloadStatus.COMPLETED); // no event: HoS restarted
        check();
        assertFalse(Files.exists(old));
        assertTrue(service.waiting("phony").isEmpty());
    }

    @Test
    void givesUpWhenTheNewDownloadStillHasNoItalian() throws Exception {
        file("Phony.-.S01E01.-.Pilot.mp4", "eng");
        when(provider.mediaInfo(any(), eq(1), eq(1))).thenReturn(Optional.of(ITALIAN));
        for (int i = 0; i < DubUpgradeService.MAX_ATTEMPTS; i++) {
            check();
            Path fresh = file("Phony.-.S01E01.-.Episode.mkv", "eng");
            Files.setLastModifiedTime(fresh, FileTime.from(NOW.minus(Duration.ofDays(1)).plusSeconds(i)));
            service.onFinished(new DownloadFinishedEvent(task.getId(), DownloadStatus.COMPLETED, fresh.toString()));
            task = null;
        }
        assertTrue(service.waiting("phony").isEmpty());
        assertEquals(0, check(), "not again");
    }

    @Test
    void oldFilesAndNoSettingAreLeftAlone() throws Exception {
        Path f = file("Phony.-.S01E01.-.Pilot.mp4", "eng");
        Files.setLastModifiedTime(f, FileTime.from(NOW.minus(Duration.ofDays(91))));
        check();
        assertTrue(service.waiting("phony").isEmpty(), "older than 90 days");

        file("Phony.-.S01E02.-.Two.mp4", "eng");
        properties.getMonitoring().setDubUpgradeDays(0);
        check();
        assertTrue(service.waiting("phony").isEmpty(), "turned off");
    }

    @Test
    void aFileDeletedByHandIsForgotten() throws Exception {
        Path f = file("Phony.-.S01E01.-.Pilot.mp4", "eng");
        check();
        Files.delete(f);
        check();
        assertTrue(service.waiting("phony").isEmpty());
    }
}
