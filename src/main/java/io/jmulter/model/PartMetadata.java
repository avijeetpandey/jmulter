package io.jmulter.model;

/**
 * Immutable metadata describing a single incoming file part, extracted from the
 * {@code Content-Disposition} and {@code Content-Type} headers of a multipart
 * section <em>before</em> the body bytes are consumed.
 *
 * @param fieldName        the form field name the file was submitted under
 * @param originalFilename the client-supplied filename (may be {@code null})
 * @param contentType      the declared MIME type (may be {@code null})
 */
public record PartMetadata(String fieldName, String originalFilename, String contentType) {

    public PartMetadata {
        if (fieldName == null || fieldName.isEmpty()) {
            throw new IllegalArgumentException("fieldName must not be null or empty");
        }
    }
}
