package io.jmulter.parser;

import io.jmulter.exception.JMulterException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Low-level, streaming reader over a {@code multipart/form-data} byte stream.
 *
 * <p>It exposes the raw structure of the payload &mdash; the sequence of
 * boundary-delimited parts &mdash; without any knowledge of storage or limits.
 * Body content for each part is surfaced as an {@link InputStream}
 * ({@link PartBodyStream}) that terminates exactly at the next boundary, scanning
 * for the delimiter byte-by-byte while holding back at most {@code delimiter
 * .length} bytes. Consequently the reader's heap footprint is constant and
 * independent of payload or part size (O(1) memory).</p>
 *
 * <p>The delimiter that separates parts is {@code CRLF + "--" + boundary}. To
 * locate the very first boundary (which has no preceding CRLF when there is no
 * preamble) a synthetic CRLF is injected ahead of the stream, unifying preamble
 * skipping with normal body scanning.</p>
 */
final class MultipartStream {

    private static final byte CR = '\r';
    private static final byte LF = '\n';
    private static final byte DASH = '-';

    private final InputStream source;
    private final int maxHeaderSize;
    private final byte[] delimiter;

    /** Bytes that must be re-consumed before pulling further from {@code source}. */
    private final Deque<Integer> reprocess = new ArrayDeque<>();

    MultipartStream(InputStream source, String boundary, int maxHeaderSize) {
        this.source = source;
        this.maxHeaderSize = maxHeaderSize;
        var token = (CR_LF_DASHES + boundary);
        this.delimiter = token.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static final String CR_LF_DASHES = "\r\n--";

    /**
     * Consumes any preamble preceding the first boundary and positions the reader
     * immediately after that boundary's trailing transition bytes.
     *
     * @return {@code true} if a part follows; {@code false} if the stream is empty
     *         of parts (immediate closing boundary)
     */
    boolean skipPreamble() throws IOException {
        // Inject a CRLF so the first "--boundary" is matched by the unified
        // delimiter "\r\n--boundary" even when no real preamble exists.
        reprocess.addFirst((int) LF);
        reprocess.addFirst((int) CR);
        var preamble = new PartBodyStream();
        var sink = new byte[4096];
        while (preamble.read(sink) != -1) {
            // discard preamble bytes
        }
        return readBoundaryTransition();
    }

    /**
     * Reads the two bytes that follow a consumed boundary delimiter to determine
     * whether another part follows ("\r\n") or the stream has ended ("--").
     *
     * @return {@code true} if another part follows; {@code false} on the closing
     *         boundary
     */
    boolean readBoundaryTransition() throws IOException {
        int a = nextByte();
        int b = nextByte();
        if (a == DASH && b == DASH) {
            return false; // closing boundary
        }
        if (a == CR && b == LF) {
            return true; // another part follows
        }
        throw new JMulterException("Malformed multipart boundary transition");
    }

    /**
     * Reads and parses the header block of the current part (terminated by a blank
     * line), enforcing {@link #maxHeaderSize}. Header lines are decoded as UTF-8 so
     * that non-ASCII filenames (which browsers commonly send as raw UTF-8 bytes)
     * survive intact.
     */
    Map<String, String> readHeaders() throws IOException {
        var headers = new LinkedHashMap<String, String>();
        var line = new java.io.ByteArrayOutputStream();
        int consumed = 0;
        int prev = -1;
        while (true) {
            int b = nextByte();
            if (b == -1) {
                throw new JMulterException("Unexpected end of stream while reading headers");
            }
            if (++consumed > maxHeaderSize) {
                throw new JMulterException("Header block exceeds maximum permitted size of "
                        + maxHeaderSize + " bytes");
            }
            if (prev == CR && b == LF) {
                // End of a header line: drop the trailing CR captured into the buffer.
                var bytes = line.toByteArray();
                var text = new String(bytes, 0, bytes.length - 1, StandardCharsets.UTF_8);
                if (text.isEmpty()) {
                    break; // blank line terminates the header block
                }
                storeHeader(headers, text);
                line.reset();
            } else {
                line.write(b);
            }
            prev = b;
        }
        return headers;
    }

    private void storeHeader(Map<String, String> headers, String line) {
        int colon = line.indexOf(':');
        if (colon < 0) {
            throw new JMulterException("Malformed header line: " + line);
        }
        var name = line.substring(0, colon).trim().toLowerCase();
        var value = line.substring(colon + 1).trim();
        headers.put(name, value);
    }

    /** Returns a fresh body stream for the current part, ending at the next boundary. */
    PartBodyStream newBodyStream() {
        return new PartBodyStream();
    }

    /** Pulls the next byte, draining the reprocess buffer before the live source. */
    private int nextByte() throws IOException {
        if (!reprocess.isEmpty()) {
            return reprocess.removeFirst() & 0xff;
        }
        return source.read();
    }

    /**
     * An {@link InputStream} view over a single part's body. It emits body bytes
     * up to &mdash; but not including &mdash; the next boundary delimiter, which it
     * fully consumes before reporting end-of-stream. At most {@code delimiter
     * .length} bytes are ever buffered.
     */
    final class PartBodyStream extends InputStream {

        private final byte[] hold = new byte[delimiter.length];
        private int holdLen = 0;
        private boolean boundaryReached = false;

        @Override
        public int read() throws IOException {
            while (true) {
                if (boundaryReached) {
                    return -1;
                }
                int b = nextByte();
                if (b == -1) {
                    // Stream ended without a closing boundary: flush any held bytes
                    // then signal completion.
                    if (holdLen > 0) {
                        int out = hold[0] & 0xff;
                        reprocessHeldRemainder(-1);
                        return out;
                    }
                    boundaryReached = true;
                    throw new JMulterException("Unexpected end of stream within part body");
                }
                if (b == (delimiter[holdLen] & 0xff)) {
                    hold[holdLen++] = (byte) b;
                    if (holdLen == delimiter.length) {
                        boundaryReached = true; // full delimiter consumed
                        holdLen = 0;
                        return -1;
                    }
                    continue; // keep accumulating a potential match
                }
                if (holdLen == 0) {
                    return b; // ordinary body byte
                }
                // Mismatch after a partial match: emit the first held byte and
                // re-queue the rest (plus the current byte) for re-scanning so
                // overlapping prefixes are handled correctly (KMP-equivalent).
                int out = hold[0] & 0xff;
                reprocessHeldRemainder(b);
                return out;
            }
        }

        private void reprocessHeldRemainder(int currentByte) {
            // Re-queue hold[1..holdLen-1] followed by currentByte, preserving order
            // at the front of the reprocess buffer.
            if (currentByte != -1) {
                reprocess.addFirst(currentByte & 0xff);
            }
            for (int i = holdLen - 1; i >= 1; i--) {
                reprocess.addFirst(hold[i] & 0xff);
            }
            holdLen = 0;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            int first = read();
            if (first == -1) {
                return -1;
            }
            b[off] = (byte) first;
            int n = 1;
            // Opportunistically fill more without blocking on a fresh source read
            // when bytes are already buffered in reprocess.
            while (n < len && !boundaryReached && !reprocess.isEmpty()) {
                int next = read();
                if (next == -1) {
                    break;
                }
                b[off + n++] = (byte) next;
            }
            return n;
        }
    }
}
