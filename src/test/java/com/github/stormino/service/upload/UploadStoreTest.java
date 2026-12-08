package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
}
