package pk.clueless.ml;

/**
 * The model server could not answer: it was unreachable, too slow, answered with an error status,
 * or sent a reply in the wrong shape. The message says which, in plain words.
 */
public final class ModelServerException extends Exception {

    /**
     * @param message what went wrong; not null
     */
    public ModelServerException(String message) {
        super(message);
    }

    /**
     * @param message what went wrong; not null
     * @param cause   the underlying failure
     */
    public ModelServerException(String message, Throwable cause) {
        super(message, cause);
    }
}
