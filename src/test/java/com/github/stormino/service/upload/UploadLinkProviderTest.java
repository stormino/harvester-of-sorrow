package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import com.github.stormino.service.link.LinkControl;
import com.github.stormino.service.link.LinkException;
import com.github.stormino.service.link.LinkFile;
import com.github.stormino.service.link.LinkProgress;
import com.github.stormino.service.link.LinkResolution;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UploadLinkProviderTest {

    @TempDir
    Path dir;
    UploadStore store;
    Inbox inbox;
    UploadLinkProvider provider;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.getUpload().setPath(dir.resolve("uploads").toString());
        props.getUpload().setInboxPath(dir.resolve("inbox").toString());
        store = new UploadStore(props, JsonMapper.builder().build());
        inbox = new Inbox(props);
        provider = new UploadLinkProvider(store, inbox);
    }

    @Test
    void anUploadIsMovedIntoTheWorkDirOnceAndReusedOnRetry() throws Exception {
        Upload u = store.create("anna", "Heat.1995.mkv", 3, Map.of());
        assertThrows(LinkException.class, () -> provider.resolve(u.url()), "still uploading");
        store.append(u.id(), 0, new ByteArrayInputStream("abc".getBytes()));

        LinkResolution r = provider.resolve(u.url());
        assertEquals("Heat.1995.mkv", r.name());
        assertEquals(3L, r.files().get(0).size());
        assertFalse(provider.selectable());
        assertTrue(provider.matchScore("upload:x") > 0);
        assertEquals(0, provider.matchScore("https://x"));

        Path work = provider.workRoot().orElseThrow().resolve("task1");
        LinkFile file = r.files().get(0);
        Path out = provider.download(file, work, "Heat (1995).mkv", LinkProgress.NONE, new LinkControl());
        assertEquals("abc", Files.readString(out));
        assertTrue(store.find(u.id()).isEmpty(), "the upload is consumed");

        Path again = provider.download(file, work, "Heat (1995).mkv", LinkProgress.NONE, new LinkControl());
        assertEquals(out, again, "a retry finds the moved file");
    }

    @Test
    void inboxFilesKeepTheirFoldersAndLeaveNoEmptyFolders() throws Exception {
        Path season = Files.createDirectories(dir.resolve("inbox/Show/Season 1"));
        Path ep = Files.writeString(season.resolve("Show.S01E01.mkv"), "x");
        Files.writeString(season.resolve("Show.S01E02.mkv.part"), "partial");
        Files.writeString(season.resolve("notes.txt"), "no");
        Path fresh = Files.writeString(season.resolve("Show.S01E03.mkv"), "still copying");
        Files.setLastModifiedTime(ep, FileTime.from(Instant.now().minusSeconds(600)));
        Files.setLastModifiedTime(fresh, FileTime.from(Instant.now()));

        List<Inbox.InboxFile> files = inbox.list();
        assertEquals(List.of("Show/Season 1/Show.S01E01.mkv"), files.stream().map(Inbox.InboxFile::path).toList());
        LinkFile f = provider.resolve(files.get(0).url()).files().get(0);
        assertEquals(List.of("Show", "Season 1"), f.folders());

        assertThrows(LinkException.class, () -> provider.resolve("inbox:../uploads/x"));

        Files.delete(fresh);
        Files.delete(season.resolve("Show.S01E02.mkv.part"));
        Files.delete(season.resolve("notes.txt"));
        provider.download(f, dir.resolve("work"), "ep.mkv", LinkProgress.NONE, new LinkControl());
        assertFalse(Files.exists(dir.resolve("inbox/Show")), "emptied folders removed");
        assertTrue(Files.isDirectory(dir.resolve("inbox")), "the drop folder itself stays");
    }
}
