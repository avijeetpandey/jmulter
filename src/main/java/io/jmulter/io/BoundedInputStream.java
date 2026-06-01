package io.jmulter.io;

import io.jmulter.exception.SizeLimitExceededException;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * A decorating {@link InputStream} that enforces a hard ceiling on the number of
 * bytes that may be read through it. The instant a read would push the running
 * total <em>past</em> the configured limit, a {@link SizeLimitExceededException}
 * is thrown &mdash; before the offending bytes are surfaced to the caller.
 *
 * <p>This is the front-line guard against memory-exhaustion attacks: by wrapping
 * the raw HTTP payload (and, per-file, each part body) in a
 * {@code BoundedInputStream}, a malicious or malformed request can never coerce
 * the library into buffering more than the permitted number of bytes.</p>
 *
 * <p>The wrapper itself allocates nothing proportional to the stream length, so
 * it preserves the O(1)-memory property of the surrounding pipeline.</p>
 */
public final class BoundedInputStream extends FilterInputStream {

    private final long limit;
    private final String field;
    private long count;

    /**
     * @param in    the stream to guard
     * @param limit the maximum number of bytes that may be read (inclusive)
     * @param field a label identifying what is being bounded (e.g. a field name),
     *              or {@code null} to denote the whole request
     */
    public BoundedInputStream(InputStream in, long limit, String field) {
        super(in);
        if (limit < 0) {
            throw new IllegalArgumentException("limit must not be negative");
        }
        this.limit = limit;
        this.field = field;
    }

    public long getCount() {
        return count;
    }

    public long getLimit() {
        return limit;
    }

    @Override
    public int read() throws IOException {
        int b = in.read();
        if (b != -1) {
            increment(1);
        }
        return b;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        int n = in.read(b, off, len);
        if (n > 0) {
            increment(n);
        }
        return n;
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = in.skip(n);
        if (skipped > 0) {
            increment(skipped);
        }
        return skipped;
    }

    private void increment(long delta) {
        count += delta;
        if (count > limit) {
            throw new SizeLimitExceededException(field, limit, count);
        }
    }

    /** Marking is intentionally unsupported to keep accounting authoritative. */
    @Override
    public boolean markSupported() {
        return false;
    }
}
