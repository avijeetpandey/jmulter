package io.jmulter.parser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * Test-only helper that assembles raw {@code multipart/form-data} byte payloads
 * with precise control over boundaries, headers, and body bytes.
 */
final class MultipartBuilder {

    private final String boundary;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    MultipartBuilder(String boundary) {
        this.boundary = boundary;
    }

    MultipartBuilder preamble(String text) {
        write(text);
        return this;
    }

    MultipartBuilder field(String name, String value) {
        startPart();
        write("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n");
        write(value);
        write("\r\n");
        return this;
    }

    MultipartBuilder file(String name, String filename, String contentType, byte[] body) {
        startPart();
        var header = new StringBuilder("Content-Disposition: form-data; name=\"" + name + "\"");
        if (filename != null) {
            header.append("; filename=\"").append(filename).append('"');
        }
        header.append("\r\n");
        if (contentType != null) {
            header.append("Content-Type: ").append(contentType).append("\r\n");
        }
        header.append("\r\n");
        write(header.toString());
        writeBytes(body);
        write("\r\n");
        return this;
    }

    MultipartBuilder file(String name, String filename, String contentType, String body) {
        return file(name, filename, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    byte[] build() {
        write("--" + boundary + "--\r\n");
        return out.toByteArray();
    }

    private void startPart() {
        write("--" + boundary + "\r\n");
    }

    private void write(String s) {
        writeBytes(s.getBytes(StandardCharsets.UTF_8));
    }

    private void writeBytes(byte[] b) {
        try {
            out.write(b);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
