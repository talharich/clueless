package pk.clueless.engine;

import java.util.List;
import java.util.Objects;

import pk.clueless.dto.Clue;
import pk.clueless.geo.ScoredPlace;

/**
 * What a zoom search found for one photo. Immutable: the lists are copied when it is made.
 *
 * @param refused      true if a refuse rule fired, from the photo's clues or from a clue a
 *                     checker found; the search stopped there
 * @param outcome      the rule engine's outcome from the last rebuild (all clues so far); not
 *                     null. Its own warnings are in {@code outcome.warnings()}.
 * @param topPath      the most likely path in the final guess map, shallowest first; empty when
 *                     refused; not null
 * @param steps        every candidate checked, in the order checked; not null
 * @param checkerCalls how many times the checker was called, 0 or more; equals steps.size()
 * @param warnings     problems the search itself skipped over, such as a checker that threw;
 *                     not null
 * @param allClues     every clue the last rebuild used: the photo's clues first, then the
 *                     checker's clues in the order they were found; not null
 */
public record SearchResult(boolean refused, EngineOutcome outcome, List<ScoredPlace> topPath,
                           List<SearchStep> steps, int checkerCalls, List<String> warnings,
                           List<Clue> allClues) {

    /**
     * Makes a search result, copying the lists.
     *
     * @throws NullPointerException     if any argument or list element is null
     * @throws IllegalArgumentException if refused does not match outcome.refused(), a refused
     *                                  result has a non-empty topPath, or checkerCalls is not
     *                                  steps.size()
     */
    public SearchResult {
        Objects.requireNonNull(outcome, "outcome must not be null");
        topPath = List.copyOf(Objects.requireNonNull(topPath, "topPath must not be null"));
        steps = List.copyOf(Objects.requireNonNull(steps, "steps must not be null"));
        allClues = List.copyOf(Objects.requireNonNull(allClues, "allClues must not be null"));
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings must not be null"));
        if (refused != outcome.refused()) {
            throw new IllegalArgumentException("refused must match the outcome");
        }
        if (refused && !topPath.isEmpty()) {
            throw new IllegalArgumentException("a refused result has no top path");
        }
        if (checkerCalls != steps.size()) {
            throw new IllegalArgumentException("checkerCalls must equal the number of steps");
        }
    }
}
