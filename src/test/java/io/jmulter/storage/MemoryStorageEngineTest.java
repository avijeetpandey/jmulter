package io.jmulter.storage;

import io.jmulter.model.PartMetadata;
import io.jmulter.model.ProcessedFile;
import io.jmulter.model.StoredReference;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MemoryStorageEngineTest {

    private final MemoryStorageEngine engine = new MemoryStorageEngine();

    @Test
    void storesExactBytesAndSize() throws IOException {
        var payload = "hello world".getBytes(StandardCharsets.UTF_8);
        var metadata = new PartMetadata("avatar", "a.txt", "text/plain");

        ProcessedFile result = engine.handleFile(metadata, new ByteArrayInputStream(payload));

        assertEquals("avatar", result.fieldName());
        assertEquals("a.txt", result.originalFilename());
        assertEquals("text/plain", result.contentType());
        assertEquals(payload.length, result.size());

        var memory = assertInstanceOf(StoredReference.Memory.class, result.reference());
        assertArrayEquals(payload, memory.bytes());
    }

    @Test
    void storedBytesAreImmutableCopies() throws IOException {
        var payload = new byte[] {1, 2, 3, 4};
        var metadata = new PartMetadata("f", "f.bin", "application/octet-stream");

        var result = engine.handleFile(metadata, new ByteArrayInputStream(payload));
        var memory = (StoredReference.Memory) result.reference();

        // Mutating the original payload must not affect stored bytes.
        payload[0] = 99;
        assertEquals(1, memory.bytes()[0]);

        // Each accessor call returns a distinct defensive copy.
        assertNotSame(memory.bytes(), memory.bytes());
        assertArrayEquals(memory.bytes(), memory.bytes());
    }

    @Test
    void handlesEmptyStream() throws IOException {
        var metadata = new PartMetadata("empty", "", "text/plain");
        var result = engine.handleFile(metadata, new ByteArrayInputStream(new byte[0]));

        assertEquals(0, result.size());
        assertArrayEquals(new byte[0], ((StoredReference.Memory) result.reference()).bytes());
    }

    @Test
    void handlesLargeMultiChunkStream() throws IOException {
        var payload = new byte[100_000];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = (byte) (i % 251);
        }
        var metadata = new PartMetadata("big", "big.dat", null);

        var result = engine.handleFile(metadata, new ByteArrayInputStream(payload));

        assertEquals(payload.length, result.size());
        assertArrayEquals(payload, ((StoredReference.Memory) result.reference()).bytes());
    }

    @Test
    void removeFileIsNoOp() {
        var file = new ProcessedFile("f", "f", "t", 0, new StoredReference.Memory(new byte[0]));
        // Must not throw.
        engine.removeFile(file);
    }

    @Test
    void rejectsNullFieldNameInMetadata() {
        assertThrows(IllegalArgumentException.class,
                () -> new PartMetadata(null, "x", "y"));
    }

    @Test
    void readsThroughStreamReturningSingleBytes() throws IOException {
        // A stream whose read(byte[]) returns one byte at a time exercises the loop.
        InputStream trickle = new InputStream() {
            private final byte[] data = "abc".getBytes(StandardCharsets.UTF_8);
            private int pos = 0;

            @Override
            public int read() {
                return pos < data.length ? (data[pos++] & 0xff) : -1;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                if (pos >= data.length) return -1;
                b[off] = data[pos++];
                return 1; // deliberately one byte per call
            }
        };

        var result = engine.handleFile(new PartMetadata("f", "f", null), trickle);
        assertArrayEquals("abc".getBytes(StandardCharsets.UTF_8),
                ((StoredReference.Memory) result.reference()).bytes());
    }
}
