package io.jmulter.parser;

import io.jmulter.model.PartMetadata;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Test-only {@link PartHandler} that records every field and fully reads every
 * file body for later assertion.
 */
final class RecordingHandler implements PartHandler {

    record CapturedFile(PartMetadata metadata, byte[] body) {
        String bodyAsString() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    final Map<String, String> fields = new LinkedHashMap<>();
    final List<CapturedFile> files = new ArrayList<>();

    @Override
    public void handleField(String fieldName, String value) {
        fields.put(fieldName, value);
    }

    @Override
    public void handleFile(PartMetadata metadata, InputStream body) throws IOException {
        var buffer = new ByteArrayOutputStream();
        var chunk = new byte[1024];
        int read;
        while ((read = body.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
        }
        files.add(new CapturedFile(metadata, buffer.toByteArray()));
    }

    CapturedFile fileAt(int index) {
        return files.get(index);
    }
}
