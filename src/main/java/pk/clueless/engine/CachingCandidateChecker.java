package pk.clueless.engine;

import java.util.List;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;

/** Caches another checker's answers. */
public final class CachingCandidateChecker implements CandidateChecker {

    public CachingCandidateChecker(CandidateChecker delegate) {
    }

    @Override
    public List<Clue> check(String place, Level level) {
        throw new UnsupportedOperationException("not written yet");
    }
}
