package io.jmulter.parser;

import io.jmulter.config.JMulterLimits;
import io.jmulter.exception.FileCountLimitExceededException;
import io.jmulter.exception.JMulterException;
import io.jmulter.exception.SizeLimitExceededException;
import io.jmulter.io.BoundedInputStream;
import io.jmulter.model.PartMetadata;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * The streaming heart of JMulter. Drives a {@link MultipartStream} to walk a
 * {@code multipart/form-data} payload incrementally, classifying each part as a
 * text field or a file (by the presence of a {@code filename} in its
 * {@code Content-Disposition}) and routing it to a {@link PartHandler}.
 *
 * <p>All configured {@link JMulterLimits} are enforced as parsing proceeds, and a
 * caller-supplied {@link Predicate} file filter can reject files by metadata
 * (e.g. disallowed MIME types) so they are streamed past without ever being
 * stored. The parser never buffers an entire file or the whole request on the
 * heap.</p>
 */
public final class MultipartParser {

    private final JMulterLimits limits;
    private final Predicate<PartMetadata> fileFilter;
    private final Charset fieldCharset;

    /**
     * @param limits       resource boundaries to enforce
     * @param fileFilter   predicate accepting a file's metadata; {@code false}
     *                     skips (does not store) the file. Use a constant-true
     *                     predicate to accept everything.
     * @param fieldCharset charset used to decode text field values
     */
    public MultipartParser(JMulterLimits limits,
                           Predicate<PartMetadata> fileFilter,
                           Charset fieldCharset) {
        this.limits = Objects.requireNonNull(limits, "limits");
        this.fileFilter = Objects.requireNonNull(fileFilter, "fileFilter");
        this.fieldCharset = Objects.requireNonNull(fieldCharset, "fieldCharset");
    }

    /**
     * Parses {@code rawStream} using the given MIME {@code boundary}, dispatching
     * every part to {@code handler}.
     *
     * @throws SizeLimitExceededException     if any size limit is breached
     * @throws FileCountLimitExceededException if too many files are present
     * @throws JMulterException               on malformed input or I/O failure
     */
    public void parse(InputStream rawStream, String boundary, PartHandler handler) {
        Objects.requireNonNull(rawStream, "rawStream");
        Objects.requireNonNull(handler, "handler");
        if (boundary == null || boundary.isBlank()) {
            throw new JMulterException("Multipart boundary must not be null or blank");
        }
        try {
            drive(rawStream, boundary, handler);
        } catch (IOException e) {
            throw new JMulterException("I/O error while parsing multipart stream", e);
        }
    }

    private void drive(InputStream rawStream, String boundary, PartHandler handler) throws IOException {
        var stream = new MultipartStream(rawStream, boundary, limits.maxHeaderSize());
        boolean more = stream.skipPreamble();

        int fileCount = 0;
        int fieldCount = 0;
        int partCount = 0;

        while (more) {
            if (++partCount > limits.maxParts()) {
                throw new SizeLimitExceededException("parts", limits.maxParts(), partCount);
            }
            var headers = stream.readHeaders();
            var metadata = parseDisposition(headers);

            if (isFile(metadata)) {
                if (++fileCount > limits.maxFiles()) {
                    throw new FileCountLimitExceededException(limits.maxFiles());
                }
                handleFilePart(stream, metadata, handler);
            } else {
                if (++fieldCount > limits.maxFields()) {
                    throw new SizeLimitExceededException("fields", limits.maxFields(), fieldCount);
                }
                handleFieldPart(stream, metadata, handler);
            }
            more = stream.readBoundaryTransition();
        }
    }

    private void handleFilePart(MultipartStream stream, PartMetadata metadata, PartHandler handler)
            throws IOException {
        var body = stream.newBodyStream();
        if (!fileFilter.test(metadata)) {
            drain(body); // rejected: stream past without storing
            return;
        }
        InputStream bounded = (limits.fileSizeLimit() == JMulterLimits.UNLIMITED)
                ? body
                : new BoundedInputStream(body, limits.fileSizeLimit(), metadata.fieldName());
        handler.handleFile(metadata, bounded);
        drain(body); // ensure the part is fully consumed up to its boundary
    }

    private void handleFieldPart(MultipartStream stream, PartMetadata metadata, PartHandler handler)
            throws IOException {
        var body = stream.newBodyStream();
        var buffer = new ByteArrayOutputStream();
        var chunk = new byte[4096];
        long total = 0;
        int read;
        while ((read = body.read(chunk)) != -1) {
            total += read;
            if (total > limits.fieldSizeLimit()) {
                throw new SizeLimitExceededException(metadata.fieldName(),
                        limits.fieldSizeLimit(), total);
            }
            buffer.write(chunk, 0, read);
        }
        handler.handleField(metadata.fieldName(), buffer.toString(fieldCharset));
    }

    private static void drain(InputStream body) throws IOException {
        var sink = new byte[8192];
        while (body.read(sink) != -1) {
            // discard remaining bytes through to the boundary
        }
    }

    private static boolean isFile(PartMetadata metadata) {
        return metadata.originalFilename() != null;
    }

    /**
     * Extracts {@link PartMetadata} from a part's headers, parsing the
     * {@code Content-Disposition} for the field name and optional filename.
     */
    private PartMetadata parseDisposition(Map<String, String> headers) {
        var disposition = headers.get("content-disposition");
        if (disposition == null) {
            throw new JMulterException("Part is missing a Content-Disposition header");
        }
        var fieldName = extractParameter(disposition, "name");
        if (fieldName == null || fieldName.isEmpty()) {
            throw new JMulterException("Content-Disposition is missing a 'name' parameter");
        }
        if (fieldName.length() > limits.fieldNameSizeLimit()) {
            throw new SizeLimitExceededException(fieldName,
                    limits.fieldNameSizeLimit(), fieldName.length());
        }
        var filename = extractParameter(disposition, "filename");
        var contentType = headers.get("content-type");
        return new PartMetadata(fieldName, filename, contentType);
    }

    /**
     * Extracts a quoted parameter value (e.g. {@code name="field"}) from a header
     * value. Returns {@code null} when the parameter is absent. An explicitly
     * empty value ({@code filename=""}) is preserved as an empty string.
     */
    private static String extractParameter(String header, String parameter) {
        var needle = parameter + "=\"";
        int start = header.indexOf(needle);
        if (start < 0) {
            return null;
        }
        start += needle.length();
        int end = header.indexOf('"', start);
        if (end < 0) {
            throw new JMulterException("Unterminated quoted parameter '" + parameter
                    + "' in header: " + header);
        }
        return header.substring(start, end);
    }
}
