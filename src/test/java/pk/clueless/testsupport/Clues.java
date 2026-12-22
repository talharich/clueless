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

    /**
     * A clue of this type pointing at a place. A MAP clue is a map match of a sign named
     * "sign for PLACE"; a TEXT or LOOK clue is a direct guess that names no sign.
     */
    public static Clue at(EvidenceType type, String place, Level level, double strength) {
        if (type == EvidenceType.MAP) {
            return new Clue(type, ClueKind.MAP_MATCH, "seen " + place, Optional.of(place), Optional.of(level),
                    strength, OptionalDouble.empty(), Optional.of("sign for " + place));
        }
        return new Clue(type, ClueKind.PLACE_GUESS, "seen " + place, Optional.of(place), Optional.of(level), strength,
                OptionalDouble.empty());
    }

    /** A LOOK clue saying the scene is a private house. */
    public static Clue privateHouse() {
        return new Clue(EvidenceType.LOOK, ClueKind.SCENE_KIND, "private_house", Optional.empty(), Optional.empty(),
                0.9, OptionalDouble.empty());
    }
}
