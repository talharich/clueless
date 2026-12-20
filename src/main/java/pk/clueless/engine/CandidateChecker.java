package pk.clueless.engine;

import java.util.List;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;

/**
 * Checks whether the photo fits one candidate place, for example by looking up real place
 * names and photos there ("go fetch" in the architecture doc). The real one is built later.
 */
public interface CandidateChecker {

    /**
     * Looks for evidence about one candidate.
     *
     * @param place a place in the tree at exactly {@code level}; not null
     * @param level the place's level: PROVINCE, CITY or AREA; not null
     * @return new clues about whether the photo fits this place, normally MAP_MATCH clues; may be
     *         empty, never null, no null elements
     * @throws RuntimeException if the lookup fails; {@link ZoomSearch} treats that as no clues
     */
    List<Clue> check(String place, Level level);
}
