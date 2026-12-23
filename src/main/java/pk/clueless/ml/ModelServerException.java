package pk.clueless.ml;

/**
 * The model server could not answer: it was unreachable, too slow, answered with an error status,
 * or sent a reply in the wrong shape. The message says which, in plain words.
 */
public final class ModelServerException extends Exception {

    private static final long serialVersionUID = 1L;

    /** The HTTP status, or 0; set once in the constructor. */
    private final int status;

    /**
     * @param message what went wrong; not null
     */
    public ModelServerException(String message) {
        this(message, 0);
    }

    /**
     * @param message what went wrong; not null
     * @param status  the HTTP status the server answered with, or 0 if no answer came back
     */
    public ModelServerException(String message, int status) {
        super(message);
        this.status = status;
    }

    /**
     * @param message what went wrong; not null
     * @param cause   the underlying failure
     */
    public ModelServerException(String message, Throwable cause) {
        super(message, cause);
        this.status = 0;
    }

    /**
     * The HTTP status the server answered with.
     *
     * @return the status, e.g. 503, or 0 if no HTTP answer came back (unreachable, timed out,
     *         unreadable reply, or the photo file could not be read)
     */
    public int status() {
        return status;
    }
}
