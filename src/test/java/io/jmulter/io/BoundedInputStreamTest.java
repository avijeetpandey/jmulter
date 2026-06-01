package io.jmulter.io;

import io.jmulter.exception.SizeLimitExceededException;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;

class BoundedInputStreamTest {

    private static InputStream of(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void readsFreelyUpToLimit() throws IOException {
        var bounded = new BoundedInputStream(of("12345"), 5, "f");
        var data = bounded.readAllBytes();
        assertEquals("12345", new String(data, StandardCharsets.UTF_8));
        assertEquals(5, bounded.getCount());
    }

    @Test
    void throwsWhenLimitExceededBulkRead() {
        var bounded = new BoundedInputStream(of("123456"), 5, "avatar");
        var ex = assertThrows(SizeLimitExceededException.class, bounded::readAllBytes);
        assertEquals("avatar", ex.getField());
        assertEquals(5, ex.getLimit());
    }

    @Test
    void throwsWhenLimitExceededSingleByteRead() {
        var bounded = new BoundedInputStream(of("ab"), 1, null);
        assertThrows(SizeLimitExceededException.class, () -> {
            bounded.read();
            bounded.read(); // second byte exceeds limit of 1
        });
    }

    @Test
    void zeroLimitThrowsOnFirstByte() {
        var bounded = new BoundedInputStream(of("x"), 0, "f");
        assertThrows(SizeLimitExceededException.class, bounded::read);
    }

    @Test
    void emptyStreamWithinLimitReturnsEof() throws IOException {
        var bounded = new BoundedInputStream(of(""), 10, "f");
        assertEquals(-1, bounded.read());
        assertEquals(0, bounded.getCount());
    }

    @Test
    void countTracksSkippedBytes() throws IOException {
        var bounded = new BoundedInputStream(of("123456789"), 100, "f");
        long skipped = bounded.skip(4);
        assertEquals(4, skipped);
        assertEquals(4, bounded.getCount());
    }

    @Test
    void skipBeyondLimitThrows() {
        var bounded = new BoundedInputStream(of("123456789"), 3, "f");
        assertThrows(SizeLimitExceededException.class, () -> bounded.skip(5));
    }

    @Test
    void markIsNotSupported() {
        var bounded = new BoundedInputStream(of("x"), 10, "f");
        assertFalse(bounded.markSupported());
    }

    @Test
    void rejectsNegativeLimit() {
        assertThrows(IllegalArgumentException.class,
                () -> new BoundedInputStream(of("x"), -1, "f"));
    }
}
