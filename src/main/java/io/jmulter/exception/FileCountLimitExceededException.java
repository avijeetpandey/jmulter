package io.jmulter.exception;

/**
 * Thrown when the number of file parts in a request exceeds the configured
 * maximum file count.
 */
public class FileCountLimitExceededException extends JMulterException {

    private static final long serialVersionUID = 1L;

    private final long limit;

    public FileCountLimitExceededException(long limit) {
        super("Too many files: a maximum of " + limit + " file(s) is permitted");
        this.limit = limit;
    }

    public long getLimit() {
        return limit;
    }
}
