package io.jmulter.core;

import io.jmulter.config.JMulterLimits;
import io.jmulter.exception.JMulterException;
import io.jmulter.model.PartMetadata;
import io.jmulter.model.ProcessedFile;
import io.jmulter.parser.MultipartParser;
import io.jmulter.parser.PartHandler;
import io.jmulter.storage.StorageEngine;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * The primary user-facing facade of the JMulter library (Facade Pattern). It
 * wires together a {@link StorageEngine}, a {@link MultipartParser}, and a set of
 * {@link JMulterLimits} into a single coherent API.
 *
 * <p>Instances are created exclusively through the {@link Builder} (Builder
 * Pattern). Once built, a {@code JMulter} instance is thread-safe and may be
 * reused across requests.</p>
 *
 * <h3>Transactional cleanup</h3>
 * <p>If the parser throws any exception mid-stream (e.g. a size limit is
 * breached after several files have already been stored), {@code JMulter}
 * iterates every file persisted so far in that request and calls
 * {@link StorageEngine#removeFile} on each, ensuring no orphaned files are left
 * behind. This provides ACID-like "all-or-nothing" semantics for the file
 * storage side of a request.</p>
 */
public final class JMulter {

    private final StorageEngine storageEngine;
    private final JMulterLimits limits;
    private final Predicate<PartMetadata> fileFilter;
    private final Charset fieldCharset;

    private JMulter(Builder builder) {
        this.storageEngine = builder.storageEngine;
        this.limits = builder.limits;
        this.fileFilter = builder.fileFilter;
        this.fieldCharset = builder.fieldCharset;
    }

    /**
     * Parses the raw {@code multipart/form-data} byte stream and stores each
     * accepted file via the configured {@link StorageEngine}.
     *
     * <p>If any exception propagates out of the parsing pipeline (limit breach,
     * malformed input, I/O failure), all files that were already committed during
     * this request are rolled back via {@link StorageEngine#removeFile}. The
     * original exception is then re-thrown, annotated with the number of files
     * rolled back so that diagnostics are clear.</p>
     *
     * @param rawStream the raw HTTP request body as an {@link InputStream}
     * @param boundary  the MIME boundary extracted from the {@code Content-Type}
     *                  header (without leading {@code "--"})
     * @return an immutable {@link JMulterResult} containing all text fields and
     *         stored files
     * @throws JMulterException if parsing fails or any configured limit is
     *                          exceeded (after cleanup has been performed)
     */
    public JMulterResult parse(InputStream rawStream, String boundary) {
        Objects.requireNonNull(rawStream, "rawStream");
        Objects.requireNonNull(boundary, "boundary");

        var fields = new LinkedHashMap<String, String>();
        var files = new ArrayList<ProcessedFile>();

        var handler = new CollectingHandler(storageEngine, fields, files);
        var parser = new MultipartParser(limits, fileFilter, fieldCharset);

        try {
            parser.parse(rawStream, boundary, handler);
            return new JMulterResult(fields, files);
        } catch (Exception ex) {
            rollback(files, ex);
            // rollback re-throws; control never reaches here
            throw ex;
        }
    }

    /**
     * Attempts to remove every file accumulated so far in a failed request, then
     * re-throws the original exception enriched with cleanup context.
     */
    private void rollback(List<ProcessedFile> accumulated, Exception cause) {
        var failures = new ArrayList<String>();
        for (var file : accumulated) {
            try {
                storageEngine.removeFile(file);
            } catch (IOException ioEx) {
                failures.add(file.originalFilename() + ": " + ioEx.getMessage());
            }
        }
        if (failures.isEmpty()) {
            if (cause instanceof JMulterException jme) {
                throw jme;
            }
            throw new JMulterException("Request parsing failed (all "
                    + accumulated.size() + " file(s) cleaned up)", cause);
        } else {
            throw new JMulterException(
                    "Request parsing failed and " + failures.size()
                    + " file(s) could not be removed during cleanup: " + failures,
                    cause);
        }
    }

    // -------------------------------------------------------------------------
    // Builder
    // -------------------------------------------------------------------------

    /** Returns a new {@link Builder} for configuring a {@link JMulter} instance. */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Fluent builder for {@link JMulter}.
     *
     * <p>The {@code storageEngine} is the only mandatory field; all others have
     * sensible defaults.</p>
     */
    public static final class Builder {

        private StorageEngine storageEngine;
        private JMulterLimits limits = JMulterLimits.unlimited();
        private Predicate<PartMetadata> fileFilter = md -> true;
        private Charset fieldCharset = StandardCharsets.UTF_8;

        private Builder() {
        }

        /**
         * Sets the storage engine used to persist file parts.
         * This is the <em>required</em> field.
         */
        public Builder storageEngine(StorageEngine engine) {
            this.storageEngine = Objects.requireNonNull(engine, "storageEngine");
            return this;
        }

        /** Sets the resource limits to enforce during parsing. */
        public Builder limits(JMulterLimits limits) {
            this.limits = Objects.requireNonNull(limits, "limits");
            return this;
        }

        /**
         * Sets a predicate that gates which file parts are stored. Files whose
         * metadata fails the predicate are streamed past without being persisted.
         * Defaults to accepting all files.
         */
        public Builder fileFilter(Predicate<PartMetadata> filter) {
            this.fileFilter = Objects.requireNonNull(filter, "fileFilter");
            return this;
        }

        /** Sets the charset used to decode text field values. Default: UTF-8. */
        public Builder fieldCharset(Charset charset) {
            this.fieldCharset = Objects.requireNonNull(charset, "fieldCharset");
            return this;
        }

        /**
         * Builds and returns an immutable, thread-safe {@link JMulter} instance.
         *
         * @throws IllegalStateException if {@code storageEngine} has not been set
         */
        public JMulter build() {
            if (storageEngine == null) {
                throw new IllegalStateException("storageEngine must be configured before building");
            }
            return new JMulter(this);
        }
    }

    // -------------------------------------------------------------------------
    // Internal part handler
    // -------------------------------------------------------------------------

    /**
     * Bridges {@link PartHandler} callbacks into the accumulator collections and
     * delegates file persistence to the outer {@link StorageEngine}.
     */
    private static final class CollectingHandler implements PartHandler {

        private final StorageEngine storageEngine;
        private final Map<String, String> fields;
        private final List<ProcessedFile> files;

        CollectingHandler(StorageEngine storageEngine,
                          Map<String, String> fields,
                          List<ProcessedFile> files) {
            this.storageEngine = storageEngine;
            this.fields = fields;
            this.files = files;
        }

        @Override
        public void handleField(String fieldName, String value) {
            fields.put(fieldName, value);
        }

        @Override
        public void handleFile(PartMetadata metadata, InputStream body) throws IOException {
            var stored = storageEngine.handleFile(metadata, body);
            files.add(stored);
        }
    }
}
