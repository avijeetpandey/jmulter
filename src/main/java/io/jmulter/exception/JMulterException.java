package io.jmulter.exception;

/**
 * Base unchecked exception for all errors raised by the JMulter library.
 *
 * <p>All library-specific failures extend this type so that callers may catch a
 * single supertype to handle any JMulter-originated problem.</p>
 */
public class JMulterException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JMulterException(String message) {
        super(message);
    }

    public JMulterException(String message, Throwable cause) {
        super(message, cause);
    }
}
