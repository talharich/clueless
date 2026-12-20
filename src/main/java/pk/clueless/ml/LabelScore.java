package pk.clueless.ml;

import java.util.Objects;

/**
 * One label's score from /looks-like. Immutable.
 *
 * @param label the label that was sent; not null
 * @param score its softmax score among the labels sent together, in [0, 1]
 */
public record LabelScore(String label, double score) {

    /**
     * @throws NullPointerException     if label is null
     * @throws IllegalArgumentException if score is outside [0, 1] or NaN
     */
    public LabelScore {
        Objects.requireNonNull(label, "label must not be null");
        if (!(score >= 0.0 && score <= 1.0)) {
            throw new IllegalArgumentException("score must be in [0, 1], got " + score);
        }
    }
}
