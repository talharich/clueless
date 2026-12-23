package pk.clueless.engine;

import java.util.List;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;

/**
 * Checks whether the photo fits one candidate place, for example by comparing the photo's sign
 * texts with the real shop and landmark names there ("go fetch" in the architecture doc).
 *
 * <p>The answer depends on the photo, so it must not be cached by place alone. Data that does
 * not depend on the photo (what is in a place) may be cached, as {@link FeatureIndex} does.
 */
@FunctionalInterface
public interface CandidateChecker {

    /**
     * Looks for evidence that the photo was taken in one candidate place.
     *
     * @param place      a place in the tree at exactly {@code level}; not null
     * @param level      the place's level: PROVINCE, CITY or AREA; not null
     * @param photoClues what the clue agents found in the photo; not null, no null elements;
     *                   unmodifiable, and must not be changed
     * @return new clues about whether the photo fits this place, normally MAP_MATCH clues; may be
     *         empty, never null, no null elements
     * @throws RuntimeException if the lookup fails; {@link ZoomSearch} treats that as no clues
     */
    List<Clue> check(String place, Level level, List<Clue> photoClues);
}
