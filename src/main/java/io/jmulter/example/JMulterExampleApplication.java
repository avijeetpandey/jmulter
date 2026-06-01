package io.jmulter.example;

import io.jmulter.config.JMulterLimits;
import io.jmulter.core.JMulter;
import io.jmulter.core.JMulterResult;
import io.jmulter.exception.JMulterException;
import io.jmulter.exception.SizeLimitExceededException;
import io.jmulter.model.ProcessedFile;
import io.jmulter.model.StoredReference;
import io.jmulter.storage.DiskStorageEngine;
import io.jmulter.storage.MemoryStorageEngine;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Self-contained runnable example demonstrating the full JMulter API.
 *
 * <p>This class constructs mock {@code multipart/form-data} payloads in memory and
 * feeds them through JMulter configured with different storage engines, size
 * limits, and file filters. No HTTP server is required — the same {@link JMulter}
 * instance used here integrates directly into any servlet, Netty handler, or
 * framework that exposes the raw request body as an {@link InputStream}.</p>
 *
 * <h3>Quick integration guide</h3>
 * <pre>{@code
 * // In a servlet / Spring controller:
 * String boundary = extractBoundary(request.getContentType());
 * JMulterResult result = jMulter.parse(request.getInputStream(), boundary);
 * }</pre>
 */
public final class JMulterExampleApplication {

    private JMulterExampleApplication() {}

    public static void main(String[] args) throws IOException {
        example1_diskStorage_pdfOnly_withSizeLimit();
        example2_memoryStorage_noFilter();
        example3_limitBreachWithCleanup();
        System.out.println("\n✅  All examples completed successfully.");
    }

    // -------------------------------------------------------------------------
    // Example 1 — Disk storage, PDF-only filter, 10 MiB size limit
    // -------------------------------------------------------------------------

    static void example1_diskStorage_pdfOnly_withSizeLimit() throws IOException {
        var uploadDir = Files.createTempDirectory("jmulter-example-");

        var jMulter = JMulter.builder()
                .storageEngine(new DiskStorageEngine(uploadDir))
                .limits(JMulterLimits.builder()
                        .fileSizeLimit(10L * 1024 * 1024)   // 10 MiB per file
                        .maxFiles(5)
                        .maxFields(20)
                        .maxRequestSize(50L * 1024 * 1024)  // 50 MiB total
                        .build())
                .fileFilter(md -> "application/pdf".equals(md.contentType()))
                .build();

        var boundary = "ExampleBoundary001";
        var payload = buildPayload(boundary,
                field("title", "Annual Report"),
                field("author", "Acme Corp"),
                file("resume",    "resume.pdf",   "application/pdf",   "PDF CONTENT #1"),
                file("photo",     "photo.jpg",    "image/jpeg",        "JPEG BYTES (rejected)"),
                file("contract",  "contract.pdf", "application/pdf",   "PDF CONTENT #2"));

        JMulterResult result = jMulter.parse(toStream(payload), boundary);

        System.out.println("── Example 1: Disk Storage / PDF-only filter ──");
        System.out.println("  Fields : " + result.fields());
        System.out.printf("  Files  : %d accepted (1 JPEG filtered out)%n", result.files().size());
        for (ProcessedFile f : result.files()) {
            var diskPath = ((StoredReference.Disk) f.reference()).path();
            System.out.printf("    %-20s → %s  (%d bytes)%n",
                    f.originalFilename(), diskPath.getFileName(), f.size());
            // Cleanup temp files for the example
            Files.deleteIfExists(diskPath);
        }
        Files.deleteIfExists(uploadDir);

        assert result.files().size() == 2      : "Expected 2 PDFs accepted";
        assert result.fields().size() == 2     : "Expected 2 text fields";
        assert result.field("title").equals("Annual Report");
    }

    // -------------------------------------------------------------------------
    // Example 2 — In-memory storage, all file types, no limits
    // -------------------------------------------------------------------------

    static void example2_memoryStorage_noFilter() {
        var jMulter = JMulter.builder()
                .storageEngine(new MemoryStorageEngine())
                .build();

        var boundary = "ExampleBoundary002";
        var payload = buildPayload(boundary,
                field("note", "こんにちは — Unicode field value ✓"),
                file("data",  "résumé_αβγ.json", "application/json", "{\"key\":\"val\"}"),
                file("image", "photo.png",        "image/png",        "FAKE PNG BYTES"));

        JMulterResult result = jMulter.parse(toStream(payload), boundary);

        System.out.println("── Example 2: Memory Storage / Accept-all filter ──");
        System.out.println("  Fields : " + result.fields());
        for (ProcessedFile f : result.files()) {
            var mem = (StoredReference.Memory) f.reference();
            System.out.printf("    %-22s  contentType=%-20s  size=%d%n",
                    f.originalFilename(), f.contentType(), mem.bytes().length);
        }

        assert result.files().size() == 2;
        assert result.field("note").contains("Unicode");
    }

    // -------------------------------------------------------------------------
    // Example 3 — Limit breach triggers transactional cleanup
    // -------------------------------------------------------------------------

    static void example3_limitBreachWithCleanup() throws IOException {
        var uploadDir = Files.createTempDirectory("jmulter-cleanup-");

        var jMulter = JMulter.builder()
                .storageEngine(new DiskStorageEngine(uploadDir))
                .limits(JMulterLimits.builder()
                        .fileSizeLimit(4)  // intentionally tiny: 4 bytes
                        .build())
                .build();

        var boundary = "ExampleBoundary003";
        var payload = buildPayload(boundary,
                file("small", "small.txt", "text/plain", "hi"),               // 2 bytes: ok
                file("large", "large.txt", "text/plain", "this is way too large for the limit!"));

        System.out.println("── Example 3: Transactional Cleanup on Limit Breach ──");
        long filesBefore = Files.list(uploadDir).count();
        System.out.println("  Files on disk before parse : " + filesBefore);

        try {
            jMulter.parse(toStream(payload), boundary);
            System.out.println("  ERROR: exception expected but not thrown");
        } catch (SizeLimitExceededException ex) {
            System.out.println("  ✓ SizeLimitExceededException: " + ex.getMessage());
            long filesAfter = Files.list(uploadDir).count();
            System.out.println("  Files on disk after rollback: " + filesAfter);
            assert filesAfter == 0 : "Rollback failed — orphaned files remain on disk";
            System.out.println("  ✓ All orphaned files removed — disk is clean");
        } catch (JMulterException ex) {
            System.out.println("  ✓ JMulterException caught: " + ex.getMessage());
        } finally {
            Files.list(uploadDir).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
            Files.deleteIfExists(uploadDir);
        }
    }

    // -------------------------------------------------------------------------
    // Internal payload construction helpers (not part of the public API)
    // -------------------------------------------------------------------------

    private interface PartSpec {}

    private record FieldSpec(String name, String value) implements PartSpec {}

    private record FileSpec(String name, String filename, String contentType,
                            String body) implements PartSpec {}

    private static PartSpec field(String name, String value) {
        return new FieldSpec(name, value);
    }

    private static PartSpec file(String name, String filename, String ct, String body) {
        return new FileSpec(name, filename, ct, body);
    }

    private static byte[] buildPayload(String boundary, PartSpec... parts) {
        var out = new ByteArrayOutputStream();
        try {
            for (var part : parts) {
                switch (part) {
                    case FieldSpec f -> {
                        appendLine(out, "--" + boundary);
                        appendLine(out, "Content-Disposition: form-data; name=\"" + f.name() + "\"");
                        appendLine(out, "");
                        appendLine(out, f.value());
                    }
                    case FileSpec f -> {
                        appendLine(out, "--" + boundary);
                        appendLine(out, "Content-Disposition: form-data; name=\"" + f.name()
                                + "\"; filename=\"" + f.filename() + "\"");
                        appendLine(out, "Content-Type: " + f.contentType());
                        appendLine(out, "");
                        out.write(f.body().getBytes(StandardCharsets.UTF_8));
                        appendLine(out, "");
                    }
                    default -> throw new IllegalArgumentException("Unknown part type: " + part);
                }
            }
            appendLine(out, "--" + boundary + "--");
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return out.toByteArray();
    }

    private static void appendLine(ByteArrayOutputStream out, String line) throws IOException {
        out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private static InputStream toStream(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }
}
