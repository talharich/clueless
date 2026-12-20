package pk.clueless.safety;

import java.util.Objects;

/**
 * Whether a photo may be processed. Immutable.
 *
 * @param allowed true if the photo may go on to the clue agents
 * @param reason  why, in plain words for the evidence report; not null or blank
 */
public record GateResult(boolean allowed, String reason) {

    /**
     * @throws NullPointerException     if reason is null
     * @throws IllegalArgumentException if reason is blank
     */
    public GateResult {
        Objects.requireNonNull(reason, "reason must not be null");
        if (reason.isBlank()) {
            throw new IllegalArgumentException("reason must not be blank");
        }
    }

    /**
     * @return a result that lets the photo through
     */
    public static GateResult allow() {
        return new GateResult(true, "passed the privacy check");
    }
}
