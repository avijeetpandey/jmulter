package io.jmulter.storage;

import io.jmulter.model.PartMetadata;
import io.jmulter.model.ProcessedFile;
import io.jmulter.model.StoredReference;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A {@link StorageEngine} that buffers each file entirely into an immutable
 * {@code byte[]} held on the heap.
 *
 * <p>This engine deliberately violates the O(1) memory guarantee of the disk
 * engine and is intended only for small payloads or test scenarios where direct
 * in-memory access to the bytes is required. The defensive copying performed by
 * {@link StoredReference.Memory} ensures the stored content cannot be mutated
 * after the fact.</p>
 */
public final class MemoryStorageEngine implements StorageEngine {

    private static final int COPY_BUFFER = 8 * 1024;

    @Override
    public ProcessedFile handleFile(PartMetadata metadata, InputStream content) throws IOException {
        var buffer = new ByteArrayOutputStream();
        var chunk = new byte[COPY_BUFFER];
        int read;
        while ((read = content.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
        }
        var bytes = buffer.toByteArray();
        return ProcessedFile.of(metadata, bytes.length, new StoredReference.Memory(bytes));
    }

    @Override
    public void removeFile(ProcessedFile file) {
        // In-memory content is reclaimed by the garbage collector once the
        // ProcessedFile (and its StoredReference) become unreachable. There is no
        // external resource to release, so removal is an idempotent no-op.
    }
}
