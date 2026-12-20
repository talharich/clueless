package pk.clueless.engine;

import java.util.List;

import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.geo.PlaceTree;

/**
 * Applies parsed rules to the clues found for one photo.
 */
public final class RuleEngine {

    /**
     * Applies rules to clues.
     */
    public EngineOutcome apply(List<Rule> rules, List<Clue> clues, GuessMap map, PlaceTree places) {
        throw new UnsupportedOperationException("not written yet");
    }
}
