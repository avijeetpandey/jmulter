package io.jmulter.storage;

import io.jmulter.model.PartMetadata;
import io.jmulter.model.ProcessedFile;
import io.jmulter.model.StoredReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiskStorageEngineTest {

    @Test
    void streamsBytesToDiskWithCorrectSize(@TempDir Path dir) throws IOException {
        var engine = new DiskStorageEngine(dir);
        var payload = "the quick brown fox".getBytes(StandardCharsets.UTF_8);
        var metadata = new PartMetadata("doc", "report.PDF", "application/pdf");

        ProcessedFile result = engine.handleFile(metadata, new ByteArrayInputStream(payload));

        assertEquals(payload.length, result.size());
        var disk = assertInstanceOf(StoredReference.Disk.class, result.reference());
        assertTrue(Files.exists(disk.path()));
        assertTrue(disk.path().startsWith(dir.toAbsolutePath().normalize()));
        assertArrayEquals(payload, Files.readAllBytes(disk.path()));
        // Default strategy carries over a sanitized, lower-cased extension.
        assertTrue(disk.path().getFileName().toString().endsWith(".pdf"));
    }

    @Test
    void createsDestinationDirectoryIfMissing(@TempDir Path dir) throws IOException {
        var nested = dir.resolve("a/b/c");
        var engine = new DiskStorageEngine(nested);
        assertTrue(Files.isDirectory(nested));

        var result = engine.handleFile(
                new PartMetadata("f", "x.bin", null),
                new ByteArrayInputStream(new byte[] {9, 8, 7}));
        assertTrue(Files.exists(((StoredReference.Disk) result.reference()).path()));
    }

    @Test
    void handlesLargeMultiChunkStream(@TempDir Path dir) throws IOException {
        var engine = new DiskStorageEngine(dir);
        var payload = new byte[250_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i % 97);
        }

        var result = engine.handleFile(new PartMetadata("big", "big.dat", null),
                new ByteArrayInputStream(payload));

        assertEquals(payload.length, result.size());
        assertArrayEquals(payload, Files.readAllBytes(((StoredReference.Disk) result.reference()).path()));
    }

    @Test
    void generatesUniqueFilenamesForRepeatedUploads(@TempDir Path dir) throws IOException {
        var engine = new DiskStorageEngine(dir);
        var meta = new PartMetadata("f", "same.txt", "text/plain");

        var a = engine.handleFile(meta, new ByteArrayInputStream("A".getBytes()));
        var b = engine.handleFile(meta, new ByteArrayInputStream("B".getBytes()));

        var pathA = ((StoredReference.Disk) a.reference()).path();
        var pathB = ((StoredReference.Disk) b.reference()).path();
        assertTrue(!pathA.equals(pathB), "filenames must be collision-resistant");
        assertEquals(2, (int) Files.list(dir).count());
    }

    @Test
    void neutralizesPathTraversalFromMaliciousFilenameStrategy(@TempDir Path dir) throws IOException {
        // A hostile strategy attempts to escape via traversal tokens. The engine
        // sanitizes the value down to a single safe path segment instead of
        // honoring the escape, so the file lands safely inside the destination.
        var engine = new DiskStorageEngine(dir, md -> "../../../../etc/evil");
        var result = engine.handleFile(new PartMetadata("f", "evil", null),
                new ByteArrayInputStream(new byte[] {1}));

        var path = ((StoredReference.Disk) result.reference()).path();
        assertTrue(path.startsWith(dir.toAbsolutePath().normalize()));
        assertEquals(dir.toAbsolutePath().normalize(), path.getParent());
        assertEquals("evil", path.getFileName().toString());
    }

    @Test
    void absolutePathFromStrategyIsContainedWithinDestination(@TempDir Path dir) throws IOException {
        // Even an absolute path is reduced to its final path segment and written
        // safely inside the destination; it can never address an external location.
        var outside = dir.getParent().resolve("sibling-target").toAbsolutePath();
        var engine = new DiskStorageEngine(dir, md -> outside.toString());

        var result = engine.handleFile(new PartMetadata("f", "x", null),
                new ByteArrayInputStream(new byte[] {1}));
        var path = ((StoredReference.Disk) result.reference()).path();

        assertTrue(path.startsWith(dir.toAbsolutePath().normalize()));
        assertEquals("sibling-target", path.getFileName().toString());
        assertFalse(Files.exists(outside));
    }

    @Test
    void traversalInClientFilenameDoesNotAffectStoredLocation(@TempDir Path dir) throws IOException {
        // The default strategy ignores the client basename entirely, so even a
        // traversal-laden filename lands safely inside the destination.
        var engine = new DiskStorageEngine(dir);
        var metadata = new PartMetadata("f", "../../../../etc/passwd", "text/plain");

        var result = engine.handleFile(metadata, new ByteArrayInputStream("x".getBytes()));
        var path = ((StoredReference.Disk) result.reference()).path();
        assertTrue(path.startsWith(dir.toAbsolutePath().normalize()));
        assertEquals(dir.toAbsolutePath().normalize(), path.getParent());
    }

    @Test
    void removeFileDeletesStoredFileAndIsIdempotent(@TempDir Path dir) throws IOException {
        var engine = new DiskStorageEngine(dir);
        var result = engine.handleFile(new PartMetadata("f", "f.bin", null),
                new ByteArrayInputStream(new byte[] {1, 2}));
        var path = ((StoredReference.Disk) result.reference()).path();
        assertTrue(Files.exists(path));

        engine.removeFile(result);
        assertFalse(Files.exists(path));
        // Second removal must not throw.
        engine.removeFile(result);
    }

    @Test
    void removeFileIgnoresNonDiskReferences(@TempDir Path dir) throws IOException {
        var engine = new DiskStorageEngine(dir);
        var memoryBacked = new ProcessedFile("f", "f", "t", 0,
                new StoredReference.Memory(new byte[0]));
        // Must silently ignore references it did not create.
        engine.removeFile(memoryBacked);
    }

    @Test
    void customFilenameStrategyIsHonored(@TempDir Path dir) throws IOException {
        var engine = new DiskStorageEngine(dir, md -> "fixed-" + md.fieldName() + ".dat");
        var result = engine.handleFile(new PartMetadata("avatar", "x", null),
                new ByteArrayInputStream(new byte[] {0}));
        var path = ((StoredReference.Disk) result.reference()).path();
        assertEquals("fixed-avatar.dat", path.getFileName().toString());
    }

    @Test
    void blankFilenameFromStrategyFallsBackToRandomName(@TempDir Path dir) throws IOException {
        var engine = new DiskStorageEngine(dir, md -> "   ");
        var result = engine.handleFile(new PartMetadata("f", "x", null),
                new ByteArrayInputStream(new byte[] {0}));
        var name = ((StoredReference.Disk) result.reference()).path().getFileName().toString();
        assertNotNull(name);
        assertFalse(name.isBlank());
    }
}
