package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** UploadStore on top of tus-java-server: what HoS reads back from the library's storage. */
class UploadStoreTest {

    @TempDir
    Path dir;
    UploadStore store;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.getUpload().setPath(dir.toString());
        props.getUpload().setMaxSize(DataSize.ofMegabytes(1));
        store = new UploadStore(props);
    }

    @Test
    void chunksArriveAndTheDataFileIsWhereHosLooks() throws IOException {
        String id = TusTestSupport.create(store, "anna", 10,
                Map.of("filename", "C:\\Videos\\Heat.1995.mkv", "year", "1995"));
        Upload u = store.find(id).orElseThrow();
        assertEquals("Heat.1995.mkv", u.fileName(), "folders stripped");
        assertEquals("anna", u.user());
        assertEquals("1995", u.metadata().get("year"));
        assertFalse(u.complete());

        assertEquals(204, TusTestSupport.patch(store, "anna", id, 0, "0123").getStatus());
        assertEquals(409, TusTestSupport.patch(store, "anna", id, 2, "xx").getStatus(), "wrong offset");
        assertEquals(404, TusTestSupport.patch(store, "bob", id, 4, "4567").getStatus(), "someone else's upload");
        assertEquals(204, TusTestSupport.patch(store, "anna", id, 4, "456789").getStatus());

        assertTrue(store.find(id).orElseThrow().complete());
        assertEquals("0123456789", Files.readString(store.dataPath(id)), "tus-java-server's storage layout");
        assertEquals(1, store.list().size());
    }

    @Test
    void refusesHugeFilesAndUnknownIds() throws IOException {
        var req = new org.springframework.mock.web.MockHttpServletRequest("POST", UploadStore.UPLOAD_URI);
        req.addHeader("Tus-Resumable", "1.0.0");
        req.addHeader("Upload-Length", String.valueOf(2 << 20));
        var res = new org.springframework.mock.web.MockHttpServletResponse();
        store.process(req, res, "anna");
        assertEquals(413, res.getStatus());

        assertTrue(store.find("../../etc").isEmpty());
        assertTrue(store.find("00000000-0000-0000-0000-000000000000").isEmpty());
    }

    @Test
    void aMissingFileNameFallsBackToTheId() throws IOException {
        String id = TusTestSupport.create(store, "anna", 1, Map.of());
        assertEquals(id, store.find(id).orElseThrow().fileName());
    }

    @Test
    void deleteRemovesEverything() throws IOException {
        String id = TusTestSupport.upload(store, "anna", "a.mkv", "abc");
        assertTrue(store.delete(id));
        assertTrue(store.find(id).isEmpty());
        assertFalse(Files.exists(store.dataPath(id)));
        assertFalse(store.delete(id));
    }

    private Path info(String id) {
        return store.dataPath(id).resolveSibling("info");
    }

    @Test
    void readsDoNotLockTheInfoFile() throws IOException {
        String id = TusTestSupport.create(store, "anna", 10, Map.of("filename", "a.mkv"));
        // tus-java-server writing the info (exclusive lock in this JVM): a locking read would fail here,
        // and before 9.3.1 HoS's read made the library's write fail instead, emptying the info file.
        try (FileChannel ch = FileChannel.open(info(id), StandardOpenOption.WRITE); FileLock ignored = ch.lock()) {
            assertEquals("a.mkv", store.find(id).orElseThrow().fileName());
        }
    }

    @Test
    void listingWhileChunksArriveNeverLosesTheUpload() throws Exception {
        int chunks = 300;
        String id = TusTestSupport.create(store, "anna", chunks, Map.of("filename", "a.mkv"));
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        Thread reader = new Thread(() -> {
            while (!done.get()) {
                store.list(); // what GET /uploads and the free-space check do
            }
        });
        reader.start();
        try {
            for (int i = 0; i < chunks; i++) {
                assertEquals(204, TusTestSupport.patch(store, "anna", id, i, "x").getStatus(), "chunk " + i);
            }
        } finally {
            done.set(true);
            reader.join();
        }
        assertTrue(store.readInfo(id).orElseThrow().getOffset() == chunks);
    }

    @Test
    void anInfoCaughtMidWriteGivesTheLastGoodRead() throws IOException {
        String id = TusTestSupport.create(store, "anna", 10, Map.of("filename", "a.mkv"));
        assertTrue(store.find(id).isPresent());
        Files.write(info(id), new byte[0]);
        assertEquals("a.mkv", store.find(id).orElseThrow().fileName());
        assertEquals(1, store.list().size());

        assertTrue(store.delete(id), "an unreadable upload can still be deleted");
        assertTrue(store.find(id).isEmpty());
    }

    @Test
    void cleanupDropsUnreadableUploadsOnceOldAndKeepsFinishedOnes() throws IOException {
        String fresh = TusTestSupport.create(store, "anna", 10, Map.of());
        String old = TusTestSupport.create(store, "anna", 10, Map.of());
        String done = TusTestSupport.upload(store, "anna", "a.mkv", "abc");
        Files.write(info(fresh), new byte[0]);
        Files.write(info(old), new byte[0]);
        FileTime longAgo = FileTime.from(Instant.now().minus(2, ChronoUnit.DAYS));
        for (Path p : List.of(info(old), store.dataPath(old), info(old).getParent())) {
            Files.setLastModifiedTime(p, longAgo);
        }
        for (Path p : List.of(info(done), store.dataPath(done), info(done).getParent())) {
            Files.setLastModifiedTime(p, longAgo);
        }

        store.cleanupExpired();

        assertTrue(Files.exists(info(fresh)), "unreadable but recent: maybe still in use");
        assertFalse(Files.exists(info(old).getParent()), "unreadable and older than UPLOAD_EXPIRY_HOURS");
        assertTrue(store.find(done).orElseThrow().complete(), "finished: UploadService decides");
    }
}
