package io.jmulter.storage;

import io.jmulter.model.PartMetadata;
import io.jmulter.model.ProcessedFile;

import java.io.IOException;
import java.io.InputStream;

/**
 * Strategy interface defining how a file part's bytes are persisted and later
 * disposed of. Implementations are the pluggable backends of JMulter (memory,
 * disk, or any user-supplied target such as S3) and are wired in via the
 * Strategy Pattern.
 *
 * <p><strong>Streaming contract:</strong> {@link #handleFile} is handed a live
 * {@link InputStream} positioned at the start of the part body. Implementations
 * <em>must</em> consume it incrementally and <em>must not</em> buffer the entire
 * payload on the heap unless that is the explicit purpose of the engine (e.g.
 * {@link MemoryStorageEngine}). The stream is owned by the caller and will be
 * managed (its end delimited) by the parser; implementations should read until
 * end-of-stream but must not assume they may close the underlying request.</p>
 */
public interface StorageEngine {

    /**
     * Consume the supplied part body stream, persist it according to this
     * engine's strategy, and return an immutable {@link ProcessedFile} describing
     * the result.
     *
     * @param metadata the part's headers (field name, filename, content type)
     * @param content  the part body, to be read until end-of-stream
     * @return a fully-populated {@link ProcessedFile}
     * @throws IOException if persisting the bytes fails
     */
    ProcessedFile handleFile(PartMetadata metadata, InputStream content) throws IOException;

    /**
     * Release any resources associated with a previously stored file. Used by the
     * orchestrator to clean up orphaned files when a request fails mid-stream.
     * Implementations must be idempotent and tolerant of already-removed files.
     *
     * @param file a file previously returned by {@link #handleFile}
     * @throws IOException if removal fails for an unexpected reason
     */
    void removeFile(ProcessedFile file) throws IOException;
}
