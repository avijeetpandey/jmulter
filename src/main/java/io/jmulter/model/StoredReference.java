package io.jmulter.model;

import java.nio.file.Path;
import java.util.Arrays;

/**
 * An abstract, type-safe reference to where a processed file's bytes physically
 * reside. This is a {@code sealed} hierarchy so that the (finite) set of storage
 * backings is known at compile time, enabling exhaustive pattern matching by
 * consumers.
 *
 * <ul>
 *   <li>{@link Memory} &mdash; the bytes are held on the heap as an immutable copy.</li>
 *   <li>{@link Disk} &mdash; the bytes have been streamed to a file on the local
 *       filesystem and are referenced by an absolute {@link Path}.</li>
 * </ul>
 */
public sealed interface StoredReference permits StoredReference.Memory, StoredReference.Disk {

    /**
     * A reference to in-heap file content. Defensive copies are taken on both
     * construction and access so the stored bytes are effectively immutable.
     */
    record Memory(byte[] bytes) implements StoredReference {
        public Memory {
            bytes = (bytes == null) ? new byte[0] : bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            return (o instanceof Memory other) && Arrays.equals(bytes, other.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }

        @Override
        public String toString() {
            return "Memory[" + bytes.length + " bytes]";
        }
    }

    /**
     * A reference to file content persisted on the local filesystem.
     */
    record Disk(Path path) implements StoredReference {
        public Disk {
            if (path == null) {
                throw new IllegalArgumentException("path must not be null");
            }
        }
    }
}
