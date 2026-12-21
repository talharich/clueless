package pk.clueless.engine;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;

/**
 * A hand-written candidate checker for tests. Returns canned clues per place (or whatever a
 * given function says), can be told to throw for some places, and records every call in order.
 * Not thread safe; tests use it from one thread.
 */
final class FakeCandidateChecker implements CandidateChecker {

    /** One recorded call, with the photo clues it was given. */
    record Call(String place, Level level, List<Clue> photoClues) {
    }

    private final BiFunction<String, Level, List<Clue>> answer;
    private final Set<String> throwFor = new HashSet<>();
    private final List<Call> calls = new ArrayList<>();

    /** Answers with the canned clues for each place, and no clues for places not in the map. */
    FakeCandidateChecker(Map<String, List<Clue>> canned) {
        this((place, level) -> canned.getOrDefault(place, List.of()));
    }

    /** Answers with whatever the function returns. */
    FakeCandidateChecker(BiFunction<String, Level, List<Clue>> answer) {
        this.answer = answer;
    }

    /** A checker that never finds anything. */
    static FakeCandidateChecker empty() {
        return new FakeCandidateChecker(Map.of());
    }

    /** Makes later checks of this place throw. */
    FakeCandidateChecker throwingFor(String place) {
        throwFor.add(place);
        return this;
    }

    List<Call> calls() {
        return List.copyOf(calls);
    }

    List<String> checkedPlaces() {
        return calls.stream().map(Call::place).toList();
    }

    @Override
    public List<Clue> check(String place, Level level, List<Clue> photoClues) {
        calls.add(new Call(place, level, List.copyOf(photoClues)));
        if (throwFor.contains(place)) {
            throw new IllegalStateException("map service is down");
        }
        return answer.apply(place, level);
    }
}
