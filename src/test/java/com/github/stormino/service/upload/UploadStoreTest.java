package com.github.stormino.service.upload;

import com.github.stormino.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.util.unit.DataSize;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UploadStoreTest {

    @TempDir
    Path dir;
    UploadStore store;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.getUpload().setPath(dir.toString());
        props.getUpload().setMaxSize(DataSize.ofMegabytes(1));
        store = new UploadStore(props, JsonMapper.builder().build());
    }

    @Test
    void chunksAreAppendedAndSurviveARestart() throws IOException {
        Upload u = store.create("anna", "C:\\Videos\\Heat.1995.mkv", 10, Map.of("filename", "Heat.1995.mkv", "year", "1995"));
        assertEquals("Heat.1995.mkv", u.fileName());
        assertEquals(0, u.offset());
        assertFalse(u.complete());

        assertEquals(4, store.append(u.id(), 0, bytes("0123")).offset());
        assertThrows(UploadStore.OffsetMismatchException.class, () -> store.append(u.id(), 2, bytes("xx")));
        Upload done = store.append(u.id(), 4, bytes("456789"));
        assertTrue(done.complete());
        assertArrayEquals("0123456789".getBytes(), Files.readAllBytes(store.dataPath(u.id())));

        Upload reread = store.find(u.id()).orElseThrow();
        assertEquals("anna", reread.user());
        assertEquals("1995", reread.metadata().get("year"));
        assertEquals(1, store.list().size());
    }

    @Test
    void aBrokenConnectionKeepsWhatArrived() throws IOException {
        Upload u = store.create("anna", "a.mkv", 10, Map.of());
        InputStream broken = new InputStream() {
            int n;

            @Override
            public int read() throws IOException {
                if (n == 3) {
                    throw new IOException("connection reset");
                }
                return 'a' + n++;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (n == 3) {
                    throw new IOException("connection reset");
                }
                b[off] = (byte) read();
                return 1;
            }
        };
        assertThrows(IOException.class, () -> store.append(u.id(), 0, broken));
        assertEquals(3, store.find(u.id()).orElseThrow().offset());
    }

    @Test
    void refusesExtraBytesBadNamesAndHugeFiles() throws IOException {
        Upload u = store.create("anna", "a.mkv", 3, Map.of());
        assertThrows(UploadException.class, () -> store.append(u.id(), 0, bytes("12345")));
        assertEquals(3, store.find(u.id()).orElseThrow().offset(), "stops at the length");

        assertThrows(UploadException.class, () -> store.create("anna", "../", 1, Map.of()));
        assertThrows(UploadException.class, () -> store.create("anna", null, 1, Map.of()));
        assertThrows(UploadException.class, () -> store.create("anna", "a.mkv", -1, Map.of()));
        assertThrows(UploadStore.NoSpaceException.class, () -> store.create("anna", "big.mkv", 2 << 20, Map.of()));
    }

    @Test
    void deleteRemovesEverything() throws IOException {
        Upload u = store.create("anna", "a.mkv", 3, Map.of());
        assertTrue(store.delete(u.id()));
        assertTrue(store.find(u.id()).isEmpty());
        assertFalse(Files.exists(dir.resolve("files").resolve(u.id())));
        assertFalse(store.delete(u.id()));
        assertTrue(store.find("../../etc").isEmpty());
    }

    private static InputStream bytes(String s) {
        return new ByteArrayInputStream(s.getBytes());
    }
}
