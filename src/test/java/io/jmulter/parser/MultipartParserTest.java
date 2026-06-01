package io.jmulter.parser;

import io.jmulter.config.JMulterLimits;
import io.jmulter.exception.FileCountLimitExceededException;
import io.jmulter.exception.JMulterException;
import io.jmulter.exception.SizeLimitExceededException;
import io.jmulter.model.PartMetadata;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultipartParserTest {

    private static final String BOUNDARY = "----JMulterTestBoundary";

    private static final Predicate<PartMetadata> ACCEPT_ALL = md -> true;

    private MultipartParser parser(JMulterLimits limits, Predicate<PartMetadata> filter) {
        return new MultipartParser(limits, filter, StandardCharsets.UTF_8);
    }

    private RecordingHandler parse(byte[] payload, JMulterLimits limits,
                                   Predicate<PartMetadata> filter) {
        var handler = new RecordingHandler();
        parser(limits, filter).parse(new ByteArrayInputStream(payload), BOUNDARY, handler);
        return handler;
    }

    @Test
    void parsesSingleTextField() {
        var payload = new MultipartBuilder(BOUNDARY)
                .field("username", "alice")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);

        assertEquals(1, h.fields.size());
        assertEquals("alice", h.fields.get("username"));
        assertTrue(h.files.isEmpty());
    }

    @Test
    void parsesSingleFile() {
        var payload = new MultipartBuilder(BOUNDARY)
                .file("doc", "hello.txt", "text/plain", "file contents here")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);

        assertEquals(1, h.files.size());
        var f = h.fileAt(0);
        assertEquals("doc", f.metadata().fieldName());
        assertEquals("hello.txt", f.metadata().originalFilename());
        assertEquals("text/plain", f.metadata().contentType());
        assertEquals("file contents here", f.bodyAsString());
    }

    @Test
    void parsesMixedFieldsAndFilesInOrder() {
        var payload = new MultipartBuilder(BOUNDARY)
                .field("title", "My Title")
                .file("attachment", "a.bin", "application/octet-stream", "BINARY")
                .field("description", "some text")
                .file("photo", "p.jpg", "image/jpeg", "JPEGDATA")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);

        assertEquals(2, h.fields.size());
        assertEquals("My Title", h.fields.get("title"));
        assertEquals("some text", h.fields.get("description"));
        assertEquals(2, h.files.size());
        assertEquals("BINARY", h.fileAt(0).bodyAsString());
        assertEquals("JPEGDATA", h.fileAt(1).bodyAsString());
    }

    @Test
    void parsesEmptyFileBody() {
        var payload = new MultipartBuilder(BOUNDARY)
                .file("empty", "empty.dat", "application/octet-stream", new byte[0])
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);

        assertEquals(1, h.files.size());
        assertEquals(0, h.fileAt(0).body().length);
    }

    @Test
    void preservesUnicodeFilename() {
        var payload = new MultipartBuilder(BOUNDARY)
                .file("upload", "résumé-\u4e2d\u6587.pdf", "application/pdf", "PDF")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);
        assertEquals("résumé-\u4e2d\u6587.pdf", h.fileAt(0).metadata().originalFilename());
    }

    @Test
    void preservesBinaryBytesExactly() {
        var body = new byte[512];
        for (int i = 0; i < body.length; i++) {
            body[i] = (byte) (i % 256);
        }
        var payload = new MultipartBuilder(BOUNDARY)
                .file("blob", "blob.bin", "application/octet-stream", body)
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);
        assertArrayEquals(body, h.fileAt(0).body());
    }

    @Test
    void handlesBodyContainingBoundaryLikeByteSequences() {
        // Body contains CR, LF and dashes that partially match the delimiter but
        // are not the real boundary — exercises the held-back KMP-style matcher.
        var tricky = "line1\r\n--not-the-boundary\r\n-\r--\n--" + BOUNDARY.substring(0, 5) + "x end";
        var payload = new MultipartBuilder(BOUNDARY)
                .file("f", "tricky.txt", "text/plain", tricky)
                .field("after", "ok")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);
        assertEquals(tricky, h.fileAt(0).bodyAsString());
        assertEquals("ok", h.fields.get("after"));
    }

    @Test
    void fileFilterSkipsRejectedFilesButContinuesParsing() {
        Predicate<PartMetadata> onlyPdf = md -> "application/pdf".equals(md.contentType());
        var payload = new MultipartBuilder(BOUNDARY)
                .file("a", "a.txt", "text/plain", "REJECT ME")
                .file("b", "b.pdf", "application/pdf", "KEEP ME")
                .field("note", "still here")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), onlyPdf);

        assertEquals(1, h.files.size());
        assertEquals("KEEP ME", h.fileAt(0).bodyAsString());
        assertEquals("b.pdf", h.fileAt(0).metadata().originalFilename());
        assertEquals("still here", h.fields.get("note"));
    }

    @Test
    void enforcesFileSizeLimit() {
        var limits = JMulterLimits.builder().fileSizeLimit(4).build();
        var payload = new MultipartBuilder(BOUNDARY)
                .file("big", "big.bin", "application/octet-stream", "12345")
                .build();

        var ex = assertThrows(SizeLimitExceededException.class,
                () -> parse(payload, limits, ACCEPT_ALL));
        assertEquals("big", ex.getField());
        assertEquals(4, ex.getLimit());
    }

    @Test
    void fileExactlyAtSizeLimitIsAccepted() {
        var limits = JMulterLimits.builder().fileSizeLimit(5).build();
        var payload = new MultipartBuilder(BOUNDARY)
                .file("ok", "ok.bin", "application/octet-stream", "12345")
                .build();

        var h = parse(payload, limits, ACCEPT_ALL);
        assertEquals("12345", h.fileAt(0).bodyAsString());
    }

    @Test
    void enforcesMaxFiles() {
        var limits = JMulterLimits.builder().maxFiles(1).build();
        var payload = new MultipartBuilder(BOUNDARY)
                .file("a", "a.bin", null, "X")
                .file("b", "b.bin", null, "Y")
                .build();

        var ex = assertThrows(FileCountLimitExceededException.class,
                () -> parse(payload, limits, ACCEPT_ALL));
        assertEquals(1, ex.getLimit());
    }

    @Test
    void enforcesMaxFields() {
        var limits = JMulterLimits.builder().maxFields(1).build();
        var payload = new MultipartBuilder(BOUNDARY)
                .field("a", "1")
                .field("b", "2")
                .build();

        assertThrows(SizeLimitExceededException.class,
                () -> parse(payload, limits, ACCEPT_ALL));
    }

    @Test
    void enforcesFieldSizeLimit() {
        var limits = JMulterLimits.builder().fieldSizeLimit(3).build();
        var payload = new MultipartBuilder(BOUNDARY)
                .field("a", "toolong")
                .build();

        var ex = assertThrows(SizeLimitExceededException.class,
                () -> parse(payload, limits, ACCEPT_ALL));
        assertEquals("a", ex.getField());
    }

    @Test
    void enforcesFieldNameSizeLimit() {
        var limits = JMulterLimits.builder().fieldNameSizeLimit(3).build();
        var payload = new MultipartBuilder(BOUNDARY)
                .field("toolongname", "v")
                .build();

        assertThrows(SizeLimitExceededException.class,
                () -> parse(payload, limits, ACCEPT_ALL));
    }

    @Test
    void enforcesMaxParts() {
        var limits = JMulterLimits.builder().maxParts(2).build();
        var payload = new MultipartBuilder(BOUNDARY)
                .field("a", "1")
                .field("b", "2")
                .field("c", "3")
                .build();

        assertThrows(SizeLimitExceededException.class,
                () -> parse(payload, limits, ACCEPT_ALL));
    }

    @Test
    void fileWithoutContentTypeHasNullContentType() {
        var payload = new MultipartBuilder(BOUNDARY)
                .file("f", "f.bin", null, "data")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);
        assertNull(h.fileAt(0).metadata().contentType());
    }

    @Test
    void multipleFilesUnderSameFieldName() {
        var payload = new MultipartBuilder(BOUNDARY)
                .file("photos", "1.jpg", "image/jpeg", "ONE")
                .file("photos", "2.jpg", "image/jpeg", "TWO")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);
        assertEquals(2, h.files.size());
        assertEquals("photos", h.fileAt(0).metadata().fieldName());
        assertEquals("photos", h.fileAt(1).metadata().fieldName());
    }

    @Test
    void skipsPreambleBeforeFirstBoundary() {
        var payload = new MultipartBuilder(BOUNDARY)
                .preamble("This is epilogue/preamble text that clients sometimes send\r\n")
                .field("a", "1")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), ACCEPT_ALL);
        assertEquals("1", h.fields.get("a"));
    }

    @Test
    void rejectsBlankBoundary() {
        var ex = assertThrows(JMulterException.class, () ->
                parser(JMulterLimits.unlimited(), ACCEPT_ALL)
                        .parse(new ByteArrayInputStream(new byte[0]), "  ", new RecordingHandler()));
        assertTrue(ex.getMessage().toLowerCase().contains("boundary"));
    }

    @Test
    void throwsOnMissingContentDisposition() {
        // Hand-craft a part lacking the Content-Disposition header.
        var raw = ("--" + BOUNDARY + "\r\n"
                + "Content-Type: text/plain\r\n\r\n"
                + "body\r\n"
                + "--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8);

        assertThrows(JMulterException.class,
                () -> parse(raw, JMulterLimits.unlimited(), ACCEPT_ALL));
    }

    @Test
    void rejectedFileDoesNotCountAgainstNothingButIsNotStored() {
        Predicate<PartMetadata> rejectAll = md -> false;
        var payload = new MultipartBuilder(BOUNDARY)
                .file("a", "a.txt", "text/plain", "nope")
                .file("b", "b.txt", "text/plain", "also nope")
                .build();

        var h = parse(payload, JMulterLimits.unlimited(), rejectAll);
        assertTrue(h.files.isEmpty());
    }
}
