package pk.clueless.testsupport;

import java.util.Optional;
import java.util.OptionalDouble;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;

/** Short ways to make clues in tests. */
public final class Clues {

    private Clues() {
    }

    /** A clue of this type pointing at a place. */
    public static Clue at(EvidenceType type, String place, Level level, double strength) {
        ClueKind kind = type == EvidenceType.MAP ? ClueKind.MAP_MATCH : ClueKind.PLACE_GUESS;
        return new Clue(type, kind, "seen " + place, Optional.of(place), Optional.of(level), strength,
                OptionalDouble.empty());
    }

    /** A LOOK clue saying the scene is a private house. */
    public static Clue privateHouse() {
        return new Clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "private_house", Optional.empty(), Optional.empty(),
                0.9, OptionalDouble.empty());
    }
}
