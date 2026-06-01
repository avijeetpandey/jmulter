package io.jmulter.integration;

import io.jmulter.config.JMulterLimits;
import io.jmulter.core.JMulter;
import io.jmulter.core.JMulterResult;
import io.jmulter.exception.FileCountLimitExceededException;
import io.jmulter.exception.JMulterException;
import io.jmulter.exception.SizeLimitExceededException;
import io.jmulter.model.StoredReference;
import io.jmulter.storage.DiskStorageEngine;
import io.jmulter.storage.MemoryStorageEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration suite. Every test constructs a raw
 * {@code multipart/form-data} byte array by hand, feeds it through the full
 * JMulter stack ({@link JMulter} → {@link io.jmulter.parser.MultipartParser} →
 * {@link io.jmulter.storage.StorageEngine}), and asserts the complete observable
 * outcome — field values, file content on disk, limit breaches, and cleanup
 * correctness.
 */
class JMulterIntegrationTest {

    private static final String BOUNDARY = "----JMulterIntegration0x1A2B3C";

    // -----------------------------------------------------------------------
    // 1. Mixed text fields + multiple file uploads
    // -----------------------------------------------------------------------

    @Test
    void fullRequest_mixedFieldsAndMultipleFiles_memoryStorage() {
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("author", "Grace Hopper")
                .field("year", "1952")
                .file("source", "compiler.txt", "text/plain", "first compiler source")
                .file("binary", "program.bin", "application/octet-stream", "BINARYDATA")
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        // Text fields
        assertEquals("Grace Hopper", result.field("author"));
        assertEquals("1952", result.field("year"));

        // Files
        assertEquals(2, result.files().size());

        var f0 = result.files().get(0);
        assertEquals("source", f0.fieldName());
        assertEquals("compiler.txt", f0.originalFilename());
        assertEquals("text/plain", f0.contentType());
        assertMemoryBytes("first compiler source", f0);

        var f1 = result.files().get(1);
        assertEquals("binary", f1.fieldName());
        assertEquals("program.bin", f1.originalFilename());
        assertMemoryBytes("BINARYDATA", f1);
    }

    @Test
    void fullRequest_mixedFieldsAndMultipleFiles_diskStorage(@TempDir Path dir) throws Exception {
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("title", "Integration Test")
                .file("report", "report.pdf", "application/pdf", "PDFCONTENT")
                .file("data", "data.csv", "text/csv", "col1,col2\n1,2\n3,4")
                .field("status", "complete")
                .build();

        var result = JMulter.builder()
                .storageEngine(new DiskStorageEngine(dir))
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        // Fields are preserved regardless of interleaving with files
        assertEquals("Integration Test", result.field("title"));
        assertEquals("complete", result.field("status"));

        // Files land on disk
        assertEquals(2, result.files().size());
        assertDiskBytes("PDFCONTENT", result.files().get(0), dir);
        assertDiskBytes("col1,col2\n1,2\n3,4", result.files().get(1), dir);

        // All disk files actually exist
        for (var f : result.files()) {
            assertTrue(Files.exists(((StoredReference.Disk) f.reference()).path()));
        }
    }

    // -----------------------------------------------------------------------
    // 2. Unicode filenames and field values
    // -----------------------------------------------------------------------

    @Test
    void unicodeFilenameAndFieldValue() {
        var unicodeFilename = "résumé_\u5c71\u7530_\u041f\u0440\u0438\u043c\u0435\u0440.pdf";
        var unicodeField = "日本語テキスト — Привет мир";

        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("note", unicodeField)
                .file("cv", unicodeFilename, "application/pdf", "PDF BODY")
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertEquals(unicodeField, result.field("note"));
        assertEquals(unicodeFilename, result.files().get(0).originalFilename());
    }

    @Test
    void unicodeFilenameOnDisk(@TempDir Path dir) throws Exception {
        var filename = "档案_αβγ.txt";
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("doc", filename, "text/plain", "unicode body")
                .build();

        var result = JMulter.builder()
                .storageEngine(new DiskStorageEngine(dir))
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertEquals(filename, result.files().get(0).originalFilename());
        assertDiskBytes("unicode body", result.files().get(0), dir);
    }

    // -----------------------------------------------------------------------
    // 3. Large binary file — integrity verification
    // -----------------------------------------------------------------------

    @Test
    void largeBinaryFile_contentIntegrityOnDisk(@TempDir Path dir) throws Exception {
        var rng = new Random(0xDEADBEEFL);
        var binaryContent = new byte[512_000];
        rng.nextBytes(binaryContent);

        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("blob", "large.bin", "application/octet-stream", binaryContent)
                .build();

        var result = JMulter.builder()
                .storageEngine(new DiskStorageEngine(dir))
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertEquals(1, result.files().size());
        var f = result.files().get(0);
        assertEquals(binaryContent.length, f.size());

        var diskPath = ((StoredReference.Disk) f.reference()).path();
        assertArrayEquals(binaryContent, Files.readAllBytes(diskPath));
    }

    @Test
    void largeBinaryFile_contentIntegrityInMemory() {
        var rng = new Random(0xCAFEBABEL);
        var binaryContent = new byte[200_000];
        rng.nextBytes(binaryContent);

        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("blob", "blob.bin", "application/octet-stream", binaryContent)
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        var stored = ((StoredReference.Memory) result.files().get(0).reference()).bytes();
        assertArrayEquals(binaryContent, stored);
    }

    // -----------------------------------------------------------------------
    // 4. Edge cases — empty body, no files, single char field
    // -----------------------------------------------------------------------

    @Test
    void emptyFileBody() {
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("empty", "empty.dat", "application/octet-stream", new byte[0])
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertEquals(0, result.files().get(0).size());
        assertEquals(0, ((StoredReference.Memory) result.files().get(0).reference()).bytes().length);
    }

    @Test
    void noPartsAtAll() {
        var payload = ("--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8);
        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertTrue(result.fields().isEmpty());
        assertTrue(result.files().isEmpty());
    }

    @Test
    void onlyTextFields_noFiles() {
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("a", "1")
                .field("b", "2")
                .field("c", "3")
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertEquals(3, result.fields().size());
        assertTrue(result.files().isEmpty());
        assertEquals("1", result.field("a"));
        assertEquals("2", result.field("b"));
        assertEquals("3", result.field("c"));
    }

    @Test
    void multilineFieldValue() {
        var multiline = "line one\r\nline two\r\nline three";
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("text", multiline)
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertEquals(multiline, result.field("text"));
    }

    @Test
    void fileBodyContainingBoundaryLikeBytes() {
        // Body contains characters that spell the start of the boundary delimiter
        // but are not the full delimiter — exercises the matcher's correctness.
        var tricky = "prefix\r\n--" + BOUNDARY.substring(0, 8) + "NOT-THE-REAL-ONE\r\n--suffix";
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("tricky", "tricky.txt", "text/plain", tricky)
                .field("after", "survived")
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertMemoryBytes(tricky, result.files().get(0));
        assertEquals("survived", result.field("after"));
    }

    // -----------------------------------------------------------------------
    // 5. Limit enforcement
    // -----------------------------------------------------------------------

    @Test
    void limit_fileSizeTriggers() {
        var limits = JMulterLimits.builder().fileSizeLimit(10).build();
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("f", "f.bin", null, "this is definitely more than 10 bytes")
                .build();

        var ex = assertThrows(SizeLimitExceededException.class, () ->
                JMulter.builder()
                        .storageEngine(new MemoryStorageEngine())
                        .limits(limits)
                        .build()
                        .parse(new ByteArrayInputStream(payload), BOUNDARY));

        assertEquals("f", ex.getField());
        assertEquals(10, ex.getLimit());
    }

    @Test
    void limit_fileSizeExactlyAtBoundary_accepted() {
        var content = "exactly10b";
        assertEquals(10, content.getBytes(StandardCharsets.UTF_8).length);
        var limits = JMulterLimits.builder().fileSizeLimit(10).build();
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("f", "f.txt", "text/plain", content)
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .limits(limits)
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertMemoryBytes(content, result.files().get(0));
    }

    @Test
    void limit_maxFilesTriggers() {
        var limits = JMulterLimits.builder().maxFiles(2).build();
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("a", "a.bin", null, "A")
                .file("b", "b.bin", null, "B")
                .file("c", "c.bin", null, "C")
                .build();

        var ex = assertThrows(FileCountLimitExceededException.class, () ->
                JMulter.builder()
                        .storageEngine(new MemoryStorageEngine())
                        .limits(limits)
                        .build()
                        .parse(new ByteArrayInputStream(payload), BOUNDARY));

        assertEquals(2, ex.getLimit());
    }

    @Test
    void limit_maxFieldsTriggers() {
        var limits = JMulterLimits.builder().maxFields(2).build();
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("a", "1")
                .field("b", "2")
                .field("c", "3")
                .build();

        assertThrows(SizeLimitExceededException.class, () ->
                JMulter.builder()
                        .storageEngine(new MemoryStorageEngine())
                        .limits(limits)
                        .build()
                        .parse(new ByteArrayInputStream(payload), BOUNDARY));
    }

    @Test
    void limit_fieldSizeTriggers() {
        var limits = JMulterLimits.builder().fieldSizeLimit(5).build();
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("note", "this value is way too long")
                .build();

        var ex = assertThrows(SizeLimitExceededException.class, () ->
                JMulter.builder()
                        .storageEngine(new MemoryStorageEngine())
                        .limits(limits)
                        .build()
                        .parse(new ByteArrayInputStream(payload), BOUNDARY));

        assertEquals("note", ex.getField());
    }

    @Test
    void limit_maxPartsTriggers() {
        var limits = JMulterLimits.builder().maxParts(3).build();
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("a", "1")
                .field("b", "2")
                .field("c", "3")
                .field("d", "4")
                .build();

        assertThrows(SizeLimitExceededException.class, () ->
                JMulter.builder()
                        .storageEngine(new MemoryStorageEngine())
                        .limits(limits)
                        .build()
                        .parse(new ByteArrayInputStream(payload), BOUNDARY));
    }

    // -----------------------------------------------------------------------
    // 6. File filter
    // -----------------------------------------------------------------------

    @Test
    void fileFilter_pdfOnly_diskStorage(@TempDir Path dir) throws Exception {
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("meta", "filter test")
                .file("doc1", "notes.txt", "text/plain", "REJECT")
                .file("doc2", "report.pdf", "application/pdf", "KEEP")
                .file("doc3", "photo.jpg", "image/jpeg", "REJECT")
                .build();

        var result = JMulter.builder()
                .storageEngine(new DiskStorageEngine(dir))
                .fileFilter(md -> "application/pdf".equals(md.contentType()))
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        // Only the PDF survived
        assertEquals(1, result.files().size());
        assertEquals("report.pdf", result.files().get(0).originalFilename());
        assertEquals("application/pdf", result.files().get(0).contentType());
        assertDiskBytes("KEEP", result.files().get(0), dir);

        // No rejected files linger on disk (they were never written)
        assertEquals(1, (int) Files.list(dir).count());

        // Text field still present
        assertEquals("filter test", result.field("meta"));
    }

    @Test
    void fileFilter_rejectAll_producesNoFiles() {
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("a", "a.bin", null, "X")
                .file("b", "b.bin", null, "Y")
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .fileFilter(md -> false)
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertTrue(result.files().isEmpty());
    }

    // -----------------------------------------------------------------------
    // 7. Transactional cleanup visible from the integration level
    // -----------------------------------------------------------------------

    @Test
    void transactionalCleanup_diskFilesRemovedOnLimitBreach(@TempDir Path dir) throws Exception {
        var limits = JMulterLimits.builder().fileSizeLimit(3).build();
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("a", "a.txt", "text/plain", "ok")    // 2 bytes — fits
                .file("b", "b.txt", "text/plain", "toolong") // 7 bytes — breach
                .build();

        assertThrows(JMulterException.class, () ->
                JMulter.builder()
                        .storageEngine(new DiskStorageEngine(dir))
                        .limits(limits)
                        .build()
                        .parse(new ByteArrayInputStream(payload), BOUNDARY));

        // Destination directory must be empty (the first file was rolled back)
        var remaining = Files.list(dir).toList();
        assertTrue(remaining.isEmpty(),
                "Expected empty dir but found: " + remaining);
    }

    @Test
    void transactionalCleanup_multipleFilesAllRemoved(@TempDir Path dir) throws Exception {
        var limits = JMulterLimits.builder().maxFiles(2).build();
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("a", "a.bin", null, "A")
                .file("b", "b.bin", null, "B")
                .file("c", "c.bin", null, "C") // triggers maxFiles=2 breach
                .build();

        assertThrows(JMulterException.class, () ->
                JMulter.builder()
                        .storageEngine(new DiskStorageEngine(dir))
                        .limits(limits)
                        .build()
                        .parse(new ByteArrayInputStream(payload), BOUNDARY));

        var remaining = Files.list(dir).toList();
        assertTrue(remaining.isEmpty(),
                "Expected empty dir after rollback but found: " + remaining);
    }

    // -----------------------------------------------------------------------
    // 8. Multiple files under the same field name
    // -----------------------------------------------------------------------

    @Test
    void multipleFilesUnderSameFieldName() {
        var payload = new RawMultipartBuilder(BOUNDARY)
                .file("photos", "1.jpg", "image/jpeg", "FIRST")
                .file("photos", "2.jpg", "image/jpeg", "SECOND")
                .file("photos", "3.jpg", "image/jpeg", "THIRD")
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertEquals(3, result.files().size());
        assertEquals("FIRST",  bodyStr(result.files().get(0)));
        assertEquals("SECOND", bodyStr(result.files().get(1)));
        assertEquals("THIRD",  bodyStr(result.files().get(2)));
        assertEquals("1.jpg", result.firstFile("photos").originalFilename());
    }

    // -----------------------------------------------------------------------
    // 9. Malformed input handling
    // -----------------------------------------------------------------------

    @Test
    void malformedInput_missingContentDisposition() {
        var raw = ("--" + BOUNDARY + "\r\n"
                + "Content-Type: text/plain\r\n\r\nbody\r\n"
                + "--" + BOUNDARY + "--\r\n")
                .getBytes(StandardCharsets.UTF_8);

        assertThrows(JMulterException.class, () ->
                JMulter.builder()
                        .storageEngine(new MemoryStorageEngine())
                        .build()
                        .parse(new ByteArrayInputStream(raw), BOUNDARY));
    }

    @Test
    void malformedInput_blankBoundary() {
        assertThrows(JMulterException.class, () ->
                JMulter.builder()
                        .storageEngine(new MemoryStorageEngine())
                        .build()
                        .parse(new ByteArrayInputStream(new byte[0]), ""));
    }

    // -----------------------------------------------------------------------
    // 10. JMulterResult helpers
    // -----------------------------------------------------------------------

    @Test
    void resultHelpers_fieldAndFirstFile() {
        var payload = new RawMultipartBuilder(BOUNDARY)
                .field("key", "value")
                .file("upload", "doc.pdf", "application/pdf", "PDF")
                .build();

        var result = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build()
                .parse(new ByteArrayInputStream(payload), BOUNDARY);

        assertEquals("value", result.field("key"));
        assertNull(result.field("absent"));
        assertNotNull(result.firstFile("upload"));
        assertNull(result.firstFile("missing"));
    }

    // -----------------------------------------------------------------------
    // Assertion helpers
    // -----------------------------------------------------------------------

    private static void assertMemoryBytes(String expected, io.jmulter.model.ProcessedFile file) {
        var stored = (StoredReference.Memory) file.reference();
        assertEquals(expected, new String(stored.bytes(), StandardCharsets.UTF_8));
    }

    private static void assertDiskBytes(String expected, io.jmulter.model.ProcessedFile file,
                                        Path dir) throws Exception {
        var disk = (StoredReference.Disk) file.reference();
        assertTrue(disk.path().startsWith(dir.toAbsolutePath().normalize()));
        assertEquals(expected, Files.readString(disk.path(), StandardCharsets.UTF_8));
    }

    private static String bodyStr(io.jmulter.model.ProcessedFile file) {
        return new String(((StoredReference.Memory) file.reference()).bytes(), StandardCharsets.UTF_8);
    }
}
