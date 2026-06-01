package io.jmulter.exception;

/**
 * Thrown when an individual file, an entire request, or a single field exceeds a
 * configured byte-size limit.
 *
 * <p>The exception carries the {@link #limit} that was violated and the
 * {@link #observed} number of bytes seen at the moment of failure so that callers
 * can produce precise diagnostics or HTTP 413 responses.</p>
 */
public class SizeLimitExceededException extends JMulterException {

    private static final long serialVersionUID = 1L;

    private final long limit;
    private final long observed;
    private final String field;

    public SizeLimitExceededException(String field, long limit, long observed) {
        super(buildMessage(field, limit, observed));
        this.field = field;
        this.limit = limit;
        this.observed = observed;
    }

    private static String buildMessage(String field, long limit, long observed) {
        var target = (field == null || field.isBlank()) ? "request" : "field '" + field + "'";
        return "Size limit exceeded for " + target + ": limit=" + limit
                + " bytes, observed=" + observed + " bytes";
    }

    public long getLimit() {
        return limit;
    }

    public long getObserved() {
        return observed;
    }

    public String getField() {
        return field;
    }
}
