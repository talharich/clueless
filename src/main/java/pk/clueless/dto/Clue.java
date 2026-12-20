package pk.clueless.dto;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

import pk.clueless.dsl.ast.Level;

/**
 * One thing an agent noticed in a photo. Immutable.
 *
 * @param type         which evidence type found it; not null
 * @param kind         what sort of clue it is; not null
 * @param value        what was seen, e.g. "LESCO"; not null or blank
 * @param place        the place it points to, if any; not null, and present exactly when {@code level} is
 * @param level        the level of {@code place}; not null, and present exactly when {@code place} is
 * @param strength     how much the clue is trusted, in [0, 1]
 * @param dataAgeYears how old the data behind the clue is, in years; not null; if present, finite and &gt;= 0
 */
public record Clue(EvidenceType type, ClueKind kind, String value, Optional<String> place,
                   Optional<Level> level, double strength, OptionalDouble dataAgeYears) {

    /**
     * Makes a clue.
     *
     * @throws NullPointerException     if any argument is null
     * @throws IllegalArgumentException if value is blank, place is blank, only one of place and level
     *                                  is present, strength is outside [0, 1] or NaN, or the data age
     *                                  is negative or not finite
     */
    public Clue {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(kind, "kind must not be null");
        Objects.requireNonNull(value, "value must not be null");
        Objects.requireNonNull(place, "place must not be null (use Optional.empty())");
        Objects.requireNonNull(level, "level must not be null (use Optional.empty())");
        Objects.requireNonNull(dataAgeYears, "dataAgeYears must not be null (use OptionalDouble.empty())");
        if (value.isBlank()) {
            throw new IllegalArgumentException("value must not be blank");
        }
        if (place.isPresent() != level.isPresent()) {
            throw new IllegalArgumentException("place and level must both be present or both be empty");
        }
        if (place.isPresent() && place.get().isBlank()) {
            throw new IllegalArgumentException("place must not be blank");
        }
        if (!(strength >= 0.0 && strength <= 1.0)) {
            throw new IllegalArgumentException("strength must be in [0, 1], got " + strength);
        }
        if (dataAgeYears.isPresent()) {
            double age = dataAgeYears.getAsDouble();
            if (!(age >= 0.0 && Double.isFinite(age))) {
                throw new IllegalArgumentException("data age must be finite and >= 0, got " + age);
            }
        }
    }

    /**
     * Makes a copy of this clue with a different strength. This clue is not changed.
     *
     * @param newStrength the strength for the copy, in [0, 1]
     * @return a new clue equal to this one except for its strength
     * @throws IllegalArgumentException if newStrength is outside [0, 1] or NaN
     */
    public Clue withStrength(double newStrength) {
        return new Clue(type, kind, value, place, level, newStrength, dataAgeYears);
    }
}
