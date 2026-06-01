package io.jmulter.model;

/**
 * Immutable result describing a single file that has been fully processed and
 * committed to a {@link io.jmulter.storage.StorageEngine}.
 *
 * @param fieldName        the form field name the file was submitted under
 * @param originalFilename the client-supplied filename (may be {@code null})
 * @param contentType      the declared MIME type (may be {@code null})
 * @param size             the number of bytes actually stored
 * @param reference        a type-safe handle to where the bytes physically reside
 */
public record ProcessedFile(
        String fieldName,
        String originalFilename,
        String contentType,
        long size,
        StoredReference reference) {

    public ProcessedFile {
        if (fieldName == null || fieldName.isEmpty()) {
            throw new IllegalArgumentException("fieldName must not be null or empty");
        }
        if (size < 0) {
            throw new IllegalArgumentException("size must not be negative");
        }
        if (reference == null) {
            throw new IllegalArgumentException("reference must not be null");
        }
    }

    /**
     * Convenience factory that derives a {@code ProcessedFile} from its source
     * {@link PartMetadata}, the stored byte count, and the storage reference.
     */
    public static ProcessedFile of(PartMetadata metadata, long size, StoredReference reference) {
        return new ProcessedFile(
                metadata.fieldName(),
                metadata.originalFilename(),
                metadata.contentType(),
                size,
                reference);
    }
}
