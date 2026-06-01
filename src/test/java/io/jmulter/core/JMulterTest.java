package io.jmulter.core;

import io.jmulter.config.JMulterLimits;
import io.jmulter.exception.FileCountLimitExceededException;
import io.jmulter.exception.JMulterException;
import io.jmulter.exception.SizeLimitExceededException;
import io.jmulter.model.PartMetadata;
import io.jmulter.model.ProcessedFile;
import io.jmulter.model.StoredReference;
import io.jmulter.storage.DiskStorageEngine;
import io.jmulter.storage.MemoryStorageEngine;
import io.jmulter.storage.StorageEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JMulterTest {

    private static final String BOUNDARY = "TestBound42";

    // -----------------------------------------------------------------------
    // Multipart payload builder (inline, keeps test class self-contained)
    // -----------------------------------------------------------------------

    private static byte[] payload(MultipartPayloadBuilder b) {
        return b.build();
    }

    private static class MultipartPayloadBuilder {
        private final String boundary;
        private final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();

        MultipartPayloadBuilder(String boundary) { this.boundary = boundary; }

        MultipartPayloadBuilder field(String name, String value) {
            write("--" + boundary + "\r\n");
            write("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n");
            write(value);
            write("\r\n");
            return this;
        }

        MultipartPayloadBuilder file(String name, String filename, String ct, String body) {
            write("--" + boundary + "\r\n");
            write("Content-Disposition: form-data; name=\"" + name
                    + "\"; filename=\"" + filename + "\"\r\n");
            if (ct != null) write("Content-Type: " + ct + "\r\n");
            write("\r\n");
            writeBytes(body.getBytes(StandardCharsets.UTF_8));
            write("\r\n");
            return this;
        }

        byte[] build() { write("--" + boundary + "--\r\n"); return out.toByteArray(); }

        private void write(String s) { writeBytes(s.getBytes(StandardCharsets.UTF_8)); }
        private void writeBytes(byte[] b) {
            try { out.write(b); } catch (IOException e) { throw new RuntimeException(e); }
        }
    }

    private static InputStream stream(byte[] payload) {
        return new ByteArrayInputStream(payload);
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private JMulter memoryJMulter() {
        return JMulter.builder().storageEngine(new MemoryStorageEngine()).build();
    }

    private JMulter memoryJMulter(JMulterLimits limits) {
        return JMulter.builder().storageEngine(new MemoryStorageEngine()).limits(limits).build();
    }

    // -----------------------------------------------------------------------
    // Basic functional tests
    // -----------------------------------------------------------------------

    @Test
    void parsesTextFieldsOnly() {
        var p = new MultipartPayloadBuilder(BOUNDARY)
                .field("name", "Alice")
                .field("city", "Paris")
                .build();

        var result = memoryJMulter().parse(stream(p), BOUNDARY);

        assertEquals("Alice", result.field("name"));
        assertEquals("Paris", result.field("city"));
        assertTrue(result.files().isEmpty());
    }

    @Test
    void parsesFilesAndFields() {
        var p = new MultipartPayloadBuilder(BOUNDARY)
                .field("title", "Report")
                .file("doc", "report.txt", "text/plain", "File content here")
                .build();

        var result = memoryJMulter().parse(stream(p), BOUNDARY);

        assertEquals("Report", result.field("title"));
        assertEquals(1, result.files().size());
        var f = result.files().get(0);
        assertEquals("doc", f.fieldName());
        assertEquals("report.txt", f.originalFilename());
        assertEquals("File content here", new String(
                ((StoredReference.Memory) f.reference()).bytes(), StandardCharsets.UTF_8));
    }

    @Test
    void resultIsImmutable() {
        var p = new MultipartPayloadBuilder(BOUNDARY).field("a", "1").build();
        var result = memoryJMulter().parse(stream(p), BOUNDARY);

        assertThrows(UnsupportedOperationException.class,
                () -> result.fields().put("injected", "evil"));
        assertThrows(UnsupportedOperationException.class,
                () -> result.files().add(null));
    }

    @Test
    void fileFilterDropsRejectedFiles() {
        var jm = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .fileFilter(md -> "application/pdf".equals(md.contentType()))
                .build();

        var p = new MultipartPayloadBuilder(BOUNDARY)
                .file("a", "a.txt", "text/plain", "nope")
                .file("b", "b.pdf", "application/pdf", "yes")
                .build();

        var result = jm.parse(stream(p), BOUNDARY);
        assertEquals(1, result.files().size());
        assertEquals("b.pdf", result.files().get(0).originalFilename());
    }

    @Test
    void builderRequiresStorageEngine() {
        var ex = assertThrows(IllegalStateException.class,
                () -> JMulter.builder().build());
        assertTrue(ex.getMessage().contains("storageEngine"));
    }

    // -----------------------------------------------------------------------
    // Transactional cleanup tests
    // -----------------------------------------------------------------------

    /**
     * A StorageEngine spy that records every handled and removed file path,
     * using a real DiskStorageEngine under the hood.
     */
    static final class SpyStorageEngine implements StorageEngine {
        private final DiskStorageEngine delegate;
        final List<ProcessedFile> handled = new ArrayList<>();
        final List<ProcessedFile> removed = new ArrayList<>();
        int failAfterFiles = Integer.MAX_VALUE; // throw StorageException after N successful files

        SpyStorageEngine(Path dir) {
            this.delegate = new DiskStorageEngine(dir);
        }

        @Override
        public ProcessedFile handleFile(PartMetadata metadata, InputStream content) throws IOException {
            if (handled.size() >= failAfterFiles) {
                throw new IOException("Simulated storage failure");
            }
            var f = delegate.handleFile(metadata, content);
            handled.add(f);
            return f;
        }

        @Override
        public void removeFile(ProcessedFile file) throws IOException {
            removed.add(file);
            delegate.removeFile(file);
        }
    }

    @Test
    void transactionalCleanup_sizeLimitBreach(@TempDir Path dir) {
        // Two small files succeed; a size limit breach mid-stream triggers rollback.
        var limits = JMulterLimits.builder().fileSizeLimit(5).build();
        var spy = new SpyStorageEngine(dir);
        var jm = JMulter.builder().storageEngine(spy).limits(limits).build();

        var p = new MultipartPayloadBuilder(BOUNDARY)
                .file("a", "a.txt", "text/plain", "tiny")   // 4 bytes — ok
                .file("b", "b.txt", "text/plain", "toolong") // 7 bytes — exceeds limit
                .build();

        assertThrows(JMulterException.class,
                () -> jm.parse(stream(p), BOUNDARY));

        // The first file must have been stored then removed.
        assertEquals(1, spy.handled.size());
        assertEquals(1, spy.removed.size());
        assertEquals(spy.handled.get(0), spy.removed.get(0));
        // The actual file must be gone from disk.
        assertFalse(Files.exists(
                ((StoredReference.Disk) spy.handled.get(0).reference()).path()));
    }

    @Test
    void transactionalCleanup_fileCountBreach(@TempDir Path dir) {
        var limits = JMulterLimits.builder().maxFiles(1).build();
        var spy = new SpyStorageEngine(dir);
        var jm = JMulter.builder().storageEngine(spy).limits(limits).build();

        var p = new MultipartPayloadBuilder(BOUNDARY)
                .file("a", "a.bin", null, "X")
                .file("b", "b.bin", null, "Y") // triggers maxFiles breach
                .build();

        assertThrows(FileCountLimitExceededException.class,
                () -> jm.parse(stream(p), BOUNDARY));

        assertEquals(1, spy.handled.size());
        assertEquals(1, spy.removed.size());
        assertFalse(Files.exists(
                ((StoredReference.Disk) spy.handled.get(0).reference()).path()));
    }

    @Test
    void transactionalCleanup_storageEngineFailure(@TempDir Path dir) {
        // The storage engine itself throws on the second file.
        var spy = new SpyStorageEngine(dir);
        spy.failAfterFiles = 1;
        var jm = JMulter.builder().storageEngine(spy).build();

        var p = new MultipartPayloadBuilder(BOUNDARY)
                .file("a", "a.txt", "text/plain", "ok")
                .file("b", "b.txt", "text/plain", "fail here")
                .build();

        assertThrows(JMulterException.class,
                () -> jm.parse(stream(p), BOUNDARY));

        // First file was stored; it should have been rolled back.
        assertEquals(1, spy.handled.size());
        assertEquals(1, spy.removed.size());
    }

    @Test
    void cleanParseProducesNoRollback(@TempDir Path dir) {
        var spy = new SpyStorageEngine(dir);
        var jm = JMulter.builder().storageEngine(spy).build();

        var p = new MultipartPayloadBuilder(BOUNDARY)
                .file("a", "a.txt", "text/plain", "hello")
                .file("b", "b.txt", "text/plain", "world")
                .build();

        var result = jm.parse(stream(p), BOUNDARY);

        assertEquals(2, result.files().size());
        assertEquals(0, spy.removed.size()); // nothing rolled back on success
        // both files still on disk
        for (var f : result.files()) {
            assertTrue(Files.exists(((StoredReference.Disk) f.reference()).path()));
        }
    }

    @Test
    void transactionalCleanup_allFilesRemovedOnMalformedInput(@TempDir Path dir) {
        var spy = new SpyStorageEngine(dir);
        var jm = JMulter.builder().storageEngine(spy).build();

        // A valid first file then a malformed part (no Content-Disposition header).
        var raw = ("--" + BOUNDARY + "\r\n"
                + "Content-Disposition: form-data; name=\"ok\"; filename=\"ok.txt\"\r\n"
                + "Content-Type: text/plain\r\n\r\n"
                + "good\r\n"
                + "--" + BOUNDARY + "\r\n"
                + "Content-Type: text/plain\r\n\r\n"  // missing Content-Disposition
                + "bad\r\n"
                + "--" + BOUNDARY + "--\r\n")
                .getBytes(StandardCharsets.UTF_8);

        assertThrows(JMulterException.class,
                () -> jm.parse(new ByteArrayInputStream(raw), BOUNDARY));

        assertEquals(1, spy.removed.size());
        assertFalse(Files.exists(
                ((StoredReference.Disk) spy.handled.get(0).reference()).path()));
    }

    // -----------------------------------------------------------------------
    // JMulterResult convenience methods
    // -----------------------------------------------------------------------

    @Test
    void firstFileReturnsCorrectFile() {
        var p = new MultipartPayloadBuilder(BOUNDARY)
                .file("pics", "1.jpg", "image/jpeg", "ONE")
                .file("pics", "2.jpg", "image/jpeg", "TWO")
                .build();

        var result = memoryJMulter().parse(stream(p), BOUNDARY);
        var first = result.firstFile("pics");
        assertNotNull(first);
        assertEquals("1.jpg", first.originalFilename());
    }

    @Test
    void firstFileReturnsNullForMissingField() {
        var p = new MultipartPayloadBuilder(BOUNDARY).field("a", "1").build();
        var result = memoryJMulter().parse(stream(p), BOUNDARY);
        assertNull(result.firstFile("nonexistent"));
    }

    @Test
    void sizeLimitExceptionPropagatesFromFacade() {
        var limits = JMulterLimits.builder().fileSizeLimit(3).build();
        var p = new MultipartPayloadBuilder(BOUNDARY)
                .file("f", "f.bin", null, "toobig")
                .build();

        assertThrows(SizeLimitExceededException.class,
                () -> memoryJMulter(limits).parse(stream(p), BOUNDARY));
    }
}
