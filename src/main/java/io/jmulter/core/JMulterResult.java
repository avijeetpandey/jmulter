package io.jmulter.core;

import io.jmulter.model.ProcessedFile;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The immutable result produced by {@link JMulter#parse}. It captures every
 * text field submitted in the request and every successfully stored file.
 *
 * <p>Fields are preserved in document order; duplicate field names are supported
 * by the underlying {@link Map} (last-write wins — callers needing multi-value
 * fields should inspect the raw field map). Files are ordered in the sequence
 * they appeared in the payload.</p>
 *
 * @param fields a read-only map from field name to decoded text value
 * @param files  an unmodifiable list of all successfully stored files
 */
public record JMulterResult(Map<String, String> fields, List<ProcessedFile> files) {

    public JMulterResult {
        Objects.requireNonNull(fields, "fields");
        Objects.requireNonNull(files, "files");
        fields = Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        files = Collections.unmodifiableList(List.copyOf(files));
    }

    /** Convenience: retrieve a single field value, or {@code null} if absent. */
    public String field(String name) {
        return fields.get(name);
    }

    /** Convenience: retrieve the first file stored under {@code fieldName}. */
    public ProcessedFile firstFile(String fieldName) {
        return files.stream()
                .filter(f -> f.fieldName().equals(fieldName))
                .findFirst()
                .orElse(null);
    }
}
