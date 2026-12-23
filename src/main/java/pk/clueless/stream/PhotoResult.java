package pk.clueless.stream;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import pk.clueless.dto.Clue;
import pk.clueless.verdict.BestGuess;
import pk.clueless.verdict.Verdict;

/**
 * Everything the evidence report needs about one processed photo. Immutable.
 *
 * @param photoId    the photo's id; not null or blank
 * @param verdict    the locked verdict; not null
 * @param warnings   problems along the way (agents that timed out or failed, checker failures,
 *                   rules skipped by the engine), in the order they happened; not null
 * @param firedRules explanations of the rules that fired in the final rebuild; not null
 * @param clues      every clue the search ended with: the agents' clues, the nationwide map
 *                   lookup's and the candidate checks', in that order; empty for a refused
 *                   photo; not null
 * @param bestGuess  the most likely provinces and districts from the combined map, kept for every
 *                   photo with evidence (the evaluation scores it) but shown only when the vote did
 *                   not lock; empty for a refused photo or one with no evidence; not null
 * @param ruleTexts  the texts that made the fired rules' conditions true (see
 *                   {@link pk.clueless.engine.FiredRule#texts()}); reports show only sign text found
 *                   here or in a map match, so names on posters stay out of them; not null, copied
 */
public record PhotoResult(String photoId, Verdict verdict, List<String> warnings, List<String> firedRules,
                          List<Clue> clues, Optional<BestGuess> bestGuess, Set<String> ruleTexts) {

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
        clues = List.copyOf(Objects.requireNonNull(clues, "clues must not be null"));
        Objects.requireNonNull(bestGuess, "bestGuess must not be null (use Optional.empty())");
        ruleTexts = Set.copyOf(Objects.requireNonNull(ruleTexts, "ruleTexts must not be null"));
        if (photoId.isBlank()) {
            throw new IllegalArgumentException("photoId must not be blank");
        }
    }

    /**
     * Makes a photo result with no rule texts.
     *
     * @throws NullPointerException     if any argument or element is null
     * @throws IllegalArgumentException if photoId is blank
     */
    public PhotoResult(String photoId, Verdict verdict, List<String> warnings, List<String> firedRules,
                       List<Clue> clues, Optional<BestGuess> bestGuess) {
        this(photoId, verdict, warnings, firedRules, clues, bestGuess, Set.of());
    }

    /**
     * Makes a photo result with no best guess.
     *
     * @throws NullPointerException     if any argument or element is null
     * @throws IllegalArgumentException if photoId is blank
     */
    public PhotoResult(String photoId, Verdict verdict, List<String> warnings, List<String> firedRules,
                       List<Clue> clues) {
        this(photoId, verdict, warnings, firedRules, clues, Optional.empty());
    }

    /**
     * Makes a photo result with no clues, for a photo that never reached the search.
     *
     * @throws NullPointerException     if any argument or element is null
     * @throws IllegalArgumentException if photoId is blank
     */
    public PhotoResult(String photoId, Verdict verdict, List<String> warnings, List<String> firedRules) {
        this(photoId, verdict, warnings, firedRules, List.of());
    }
}
