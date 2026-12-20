package pk.clueless.stream;

import java.util.List;
import java.util.Objects;

import pk.clueless.verdict.Verdict;

/**
 * Everything the evidence report needs about one processed photo. Immutable.
 *
 * @param photoId    the photo's id; not null or blank
 * @param verdict    the locked verdict; not null
 * @param warnings   problems along the way (agents that timed out or failed, checker failures,
 *                   rules skipped by the engine), in the order they happened; not null
 * @param firedRules explanations of the rules that fired in the final rebuild; not null
 */
public record PhotoResult(String photoId, Verdict verdict, List<String> warnings, List<String> firedRules) {

    /**
     * Makes a photo result, copying the lists.
     *
     * @throws NullPointerException     if any argument or element is null
     * @throws IllegalArgumentException if photoId is blank
     */
    public PhotoResult {
        Objects.requireNonNull(photoId, "photoId must not be null");
        Objects.requireNonNull(verdict, "verdict must not be null");
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings must not be null"));
        firedRules = List.copyOf(Objects.requireNonNull(firedRules, "firedRules must not be null"));
        if (photoId.isBlank()) {
            throw new IllegalArgumentException("photoId must not be blank");
        }
    }
}
