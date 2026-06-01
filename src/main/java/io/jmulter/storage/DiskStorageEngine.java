package io.jmulter.storage;

import io.jmulter.exception.JMulterException;
import io.jmulter.model.PartMetadata;
import io.jmulter.model.ProcessedFile;
import io.jmulter.model.StoredReference;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.UUID;

/**
 * A {@link StorageEngine} that streams each file part directly to the local
 * filesystem in fixed-size chunks, holding only a small constant-size buffer on
 * the heap at any moment (O(1) memory regardless of file size).
 *
 * <p><strong>Security:</strong> stored filenames are generated independently of
 * the client-supplied filename (which is never trusted as a path). Only a
 * sanitized file <em>extension</em> is carried over. Every resolved target path
 * is normalized and verified to remain inside the configured destination
 * directory, defeating directory-traversal ({@code ../}) attacks.</p>
 */
public final class DiskStorageEngine implements StorageEngine {

    /** Strategy for deriving the on-disk filename for an incoming part. */
    @FunctionalInterface
    public interface FilenameStrategy {
        String generate(PartMetadata metadata);
    }

    private static final int COPY_BUFFER = 16 * 1024;

    private final Path destination;
    private final FilenameStrategy filenameStrategy;

    /**
     * Creates an engine writing into {@code destination} using the default
     * collision-resistant random filename strategy.
     */
    public DiskStorageEngine(Path destination) {
        this(destination, DiskStorageEngine::defaultFilename);
    }

    public DiskStorageEngine(Path destination, FilenameStrategy filenameStrategy) {
        this.destination = Objects.requireNonNull(destination, "destination").toAbsolutePath().normalize();
        this.filenameStrategy = Objects.requireNonNull(filenameStrategy, "filenameStrategy");
        try {
            Files.createDirectories(this.destination);
        } catch (IOException e) {
            throw new JMulterException("Unable to create destination directory: " + this.destination, e);
        }
    }

    @Override
    public ProcessedFile handleFile(PartMetadata metadata, InputStream content) throws IOException {
        var rawName = filenameStrategy.generate(metadata);
        var target = resolveSecurely(rawName);

        long total = 0;
        var chunk = new byte[COPY_BUFFER];
        try (OutputStream out = Files.newOutputStream(
                target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            int read;
            while ((read = content.read(chunk)) != -1) {
                out.write(chunk, 0, read);
                total += read;
            }
        } catch (IOException e) {
            Files.deleteIfExists(target);
            throw e;
        } catch (RuntimeException e) {
            // SizeLimitExceededException and other unchecked failures during read:
            // remove the partial file before propagating so no orphan is left on disk.
            Files.deleteIfExists(target);
            throw e;
        }
        return ProcessedFile.of(metadata, total, new StoredReference.Disk(target));
    }

    @Override
    public void removeFile(ProcessedFile file) throws IOException {
        if (file.reference() instanceof StoredReference.Disk disk) {
            Files.deleteIfExists(disk.path());
        }
    }

    /**
     * Resolves {@code rawName} (already a bare filename, no directories) against
     * the destination and asserts the normalized result stays within the
     * destination boundary.
     */
    private Path resolveSecurely(String rawName) {
        var leaf = sanitizeLeaf(rawName);
        var resolved = destination.resolve(leaf).normalize();
        if (!resolved.startsWith(destination)) {
            throw new JMulterException("Refusing to write outside destination directory: " + resolved);
        }
        if (resolved.equals(destination)) {
            throw new JMulterException("Generated filename resolved to the destination directory itself");
        }
        return resolved;
    }

    /**
     * Strips any path separators or parent references, guaranteeing a single safe
     * path segment.
     */
    private static String sanitizeLeaf(String name) {
        if (name == null || name.isBlank()) {
            return UUID.randomUUID().toString();
        }
        // Reduce to the final path element and drop traversal tokens.
        var leaf = name.replace('\\', '/');
        int slash = leaf.lastIndexOf('/');
        if (slash >= 0) {
            leaf = leaf.substring(slash + 1);
        }
        leaf = leaf.replaceAll("[\\x00-\\x1f]", "").trim();
        if (leaf.isEmpty() || leaf.equals(".") || leaf.equals("..")) {
            return UUID.randomUUID().toString();
        }
        return leaf;
    }

    /**
     * Default strategy: a random UUID base plus the sanitized extension (if any)
     * of the client filename. The client basename is intentionally discarded.
     */
    public static String defaultFilename(PartMetadata metadata) {
        var base = UUID.randomUUID().toString();
        var ext = extensionOf(metadata.originalFilename());
        return ext.isEmpty() ? base : base + ext;
    }

    private static String extensionOf(String filename) {
        if (filename == null) {
            return "";
        }
        var normalized = filename.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        var leaf = (slash >= 0) ? normalized.substring(slash + 1) : normalized;
        int dot = leaf.lastIndexOf('.');
        if (dot <= 0 || dot == leaf.length() - 1) {
            return "";
        }
        var ext = leaf.substring(dot + 1).toLowerCase();
        // Keep only conservative, filesystem-safe extension characters.
        if (!ext.matches("[a-z0-9]{1,16}")) {
            return "";
        }
        return "." + ext;
    }
}
