package io.jmulter.config;

/**
 * Immutable set of resource boundaries applied while parsing a multipart request.
 *
 * <p>Every limit defends a specific denial-of-service or memory-exhaustion vector.
 * A value of {@link #UNLIMITED} (for byte counts) or {@link #UNLIMITED_COUNT}
 * (for cardinalities) disables the corresponding check. Instances are created via
 * the {@link Builder} (Builder Pattern) and are deeply immutable.</p>
 *
 * @param fileSizeLimit      maximum bytes permitted for any single file part
 * @param maxFiles           maximum number of file parts permitted
 * @param maxFields          maximum number of non-file (text) fields permitted
 * @param fieldSizeLimit     maximum bytes permitted for any single text field value
 * @param fieldNameSizeLimit maximum length (bytes) of a field name
 * @param maxParts           maximum total number of parts (files + fields)
 * @param maxHeaderSize      maximum bytes permitted for one part's header block
 * @param maxRequestSize     maximum total bytes permitted for the whole request body
 */
public record JMulterLimits(
        long fileSizeLimit,
        int maxFiles,
        int maxFields,
        long fieldSizeLimit,
        int fieldNameSizeLimit,
        int maxParts,
        int maxHeaderSize,
        long maxRequestSize) {

    /** Sentinel disabling a byte-size limit. */
    public static final long UNLIMITED = Long.MAX_VALUE;

    /** Sentinel disabling a cardinality limit. */
    public static final int UNLIMITED_COUNT = Integer.MAX_VALUE;

    public JMulterLimits {
        requireNonNegative(fileSizeLimit, "fileSizeLimit");
        requireNonNegative(maxFiles, "maxFiles");
        requireNonNegative(maxFields, "maxFields");
        requireNonNegative(fieldSizeLimit, "fieldSizeLimit");
        requireNonNegative(fieldNameSizeLimit, "fieldNameSizeLimit");
        requireNonNegative(maxParts, "maxParts");
        if (maxHeaderSize <= 0) {
            throw new IllegalArgumentException("maxHeaderSize must be positive");
        }
        requireNonNegative(maxRequestSize, "maxRequestSize");
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must not be negative");
        }
    }

    /** Returns a builder pre-populated with permissive (but DoS-safe) defaults. */
    public static Builder builder() {
        return new Builder();
    }

    /** Convenience accessor for a fully permissive configuration. */
    public static JMulterLimits unlimited() {
        return builder().build();
    }

    /**
     * Fluent builder for {@link JMulterLimits}. Defaults mirror sensible,
     * security-conscious values (header and field-name limits are bounded by
     * default; payload size limits default to unlimited until configured).
     */
    public static final class Builder {
        private long fileSizeLimit = UNLIMITED;
        private int maxFiles = UNLIMITED_COUNT;
        private int maxFields = UNLIMITED_COUNT;
        private long fieldSizeLimit = 1024L * 1024L; // 1 MiB, matching multer's default
        private int fieldNameSizeLimit = 100;
        private int maxParts = UNLIMITED_COUNT;
        private int maxHeaderSize = 16 * 1024; // 16 KiB header block ceiling
        private long maxRequestSize = UNLIMITED;

        private Builder() {
        }

        public Builder fileSizeLimit(long bytes) {
            this.fileSizeLimit = bytes;
            return this;
        }

        public Builder maxFiles(int count) {
            this.maxFiles = count;
            return this;
        }

        public Builder maxFields(int count) {
            this.maxFields = count;
            return this;
        }

        public Builder fieldSizeLimit(long bytes) {
            this.fieldSizeLimit = bytes;
            return this;
        }

        public Builder fieldNameSizeLimit(int bytes) {
            this.fieldNameSizeLimit = bytes;
            return this;
        }

        public Builder maxParts(int count) {
            this.maxParts = count;
            return this;
        }

        public Builder maxHeaderSize(int bytes) {
            this.maxHeaderSize = bytes;
            return this;
        }

        public Builder maxRequestSize(long bytes) {
            this.maxRequestSize = bytes;
            return this;
        }

        public JMulterLimits build() {
            return new JMulterLimits(
                    fileSizeLimit,
                    maxFiles,
                    maxFields,
                    fieldSizeLimit,
                    fieldNameSizeLimit,
                    maxParts,
                    maxHeaderSize,
                    maxRequestSize);
        }
    }
}
