package pk.clueless.safety;

import java.util.Locale;
import java.util.Objects;

import pk.clueless.dto.Photo;
import pk.clueless.ml.ModelServerClient;
import pk.clueless.ml.ModelServerException;

/**
 * Privacy gate backed by the model server's private-house detector: a photo is blocked when
 * its private-house score is at least {@link #BLOCK_AT}.
 *
 * <p><b>Fails closed.</b> If the server can't be reached, is too slow, or answers with an
 * error, the photo is blocked with the reason "privacy check unavailable". Why: the gate exists
 * so that the system never locates a private home. If we let photos through whenever the check
 * is down, any outage (or anyone able to stop the server) would quietly switch the protection
 * off, and a private home could be located. Wrongly refusing a public street photo only costs
 * one answer, and the photo can be run again once the server is back; wrongly locating a
 * private home can't be undone. So when in doubt, the gate blocks.
 *
 * <p>Thread safety: the only field is a final reference to a {@link ModelServerClient}, which
 * is thread safe, so one gate can be shared by every worker thread.
 */
public final class ModelPrivacyGate implements PrivacyGate {

    /** A photo with a private-house score at or above this is blocked. */
    public static final double BLOCK_AT = 0.5;

    private final ModelServerClient client;

    /**
     * Makes a gate.
     *
     * @param client the model server client; not null
     * @throws NullPointerException if client is null
     */
    public ModelPrivacyGate(ModelServerClient client) {
        this.client = Objects.requireNonNull(client, "client must not be null");
    }

    /**
     * Checks one photo with the private-house detector.
     *
     * @param photo the photo; not null
     * @return blocked if the score is at least {@link #BLOCK_AT} or the check could not be done;
     *         allowed otherwise. Never null, never throws for server problems.
     * @throws NullPointerException if photo is null
     */
    @Override
    public GateResult check(Photo photo) {
        Objects.requireNonNull(photo, "photo must not be null");
        double score;
        try {
            score = client.privateHouse(photo.file()).privateHouseScore();
        } catch (ModelServerException | RuntimeException e) {
            return new GateResult(false, "privacy check unavailable");
        }
        String shown = String.format(Locale.ROOT, "%.2f", score);
        if (score >= BLOCK_AT) {
            return new GateResult(false, "looks like a private home (score " + shown + ")");
        }
        return new GateResult(true, "not a private home (score " + shown + ")");
    }
}
