package io.jmulter.integration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Constructs raw, spec-compliant {@code multipart/form-data} byte payloads for
 * integration testing. Each {@code Part} is appended in declaration order and the
 * closing boundary is emitted by {@link #build()}.
 */
final class RawMultipartBuilder {

    private final String boundary;
    private final List<byte[]> parts = new ArrayList<>();

    RawMultipartBuilder(String boundary) {
        this.boundary = boundary;
    }

    /** Adds a plain-text form field. */
    RawMultipartBuilder field(String name, String value) {
        return field(name, value, "text/plain; charset=UTF-8");
    }

    RawMultipartBuilder field(String name, String value, String contentType) {
        var header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "\r\n";
        var body = value.getBytes(StandardCharsets.UTF_8);
        var chunk = concat(header.getBytes(StandardCharsets.UTF_8), body, "\r\n".getBytes());
        parts.add(chunk);
        return this;
    }

    /** Adds a file part with string body (UTF-8 encoded). */
    RawMultipartBuilder file(String name, String filename, String contentType, String body) {
        return file(name, filename, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    /** Adds a file part with raw binary body. */
    RawMultipartBuilder file(String name, String filename, String contentType, byte[] body) {
        var headerStr = new StringBuilder();
        headerStr.append("--").append(boundary).append("\r\n");
        headerStr.append("Content-Disposition: form-data; name=\"").append(name).append('"');
        if (filename != null) {
            headerStr.append("; filename=\"").append(filename).append('"');
        }
        headerStr.append("\r\n");
        if (contentType != null) {
            headerStr.append("Content-Type: ").append(contentType).append("\r\n");
        }
        headerStr.append("\r\n");
        var chunk = concat(headerStr.toString().getBytes(StandardCharsets.UTF_8),
                body, "\r\n".getBytes());
        parts.add(chunk);
        return this;
    }

    /** Finalises the multipart body with the closing boundary. */
    byte[] build() {
        var out = new ByteArrayOutputStream();
        try {
            for (var part : parts) out.write(part);
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... arrays) {
        var out = new ByteArrayOutputStream();
        try {
            for (var a : arrays) out.write(a);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** Returns the MIME Content-Type header value for use in HTTP metadata. */
    String contentType() {
        return "multipart/form-data; boundary=" + boundary;
    }
}
