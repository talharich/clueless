package pk.clueless.ml;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The model server's /private-house answer. Immutable.
 *
 * @param privateHouseScore how likely the photo shows a private home, in [0, 1]
 */
public record PrivateHouseResult(@JsonProperty(value = "private_house_score", required = true) double privateHouseScore) {

    /** @throws IllegalArgumentException if the score is outside [0, 1] or NaN */
    public PrivateHouseResult {
        if (!(privateHouseScore >= 0.0 && privateHouseScore <= 1.0)) {
            throw new IllegalArgumentException("private_house_score must be in [0, 1], got " + privateHouseScore);
        }
    }
}
