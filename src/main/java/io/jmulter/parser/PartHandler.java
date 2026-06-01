package io.jmulter.parser;

import io.jmulter.model.PartMetadata;

import java.io.IOException;
import java.io.InputStream;

/**
 * Callback contract through which the {@link MultipartParser} streams parsed
 * parts to a consumer (e.g. the {@code JMulter} orchestrator). Separating parsing
 * from disposition keeps the parser free of any storage concerns (SRP).
 */
public interface PartHandler {

    /**
     * Invoked for a non-file (text) field once its full value has been read.
     *
     * @param fieldName the form field name
     * @param value     the decoded text value
     */
    void handleField(String fieldName, String value);

    /**
     * Invoked for a file part that passed the file filter. The supplied
     * {@code body} stream yields the part's bytes and terminates at the part
     * boundary; the parser guarantees the remainder is drained after this method
     * returns even if the handler does not fully consume it.
     *
     * @param metadata the part's headers (field name, filename, content type)
     * @param body     the part body stream (already size-bounded by the parser)
     * @throws IOException if the handler fails to persist the bytes
     */
    void handleFile(PartMetadata metadata, InputStream body) throws IOException;
}
