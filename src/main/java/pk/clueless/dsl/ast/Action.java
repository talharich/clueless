package pk.clueless.dsl.ast;

import java.util.List;
import java.util.Objects;

/**
 * The "then" part of a rule: what happens to the guesses when the conditions hold.
 * Every action is an immutable record. No action can lock an answer by itself;
 * only the 2-of-3 verdict lock can do that.
 */
public sealed interface Action {

    /**
     * Push the guess toward a place. strength is in the open range (0, 1):
     * 0 would do nothing and 1 would mean "certain", which no single clue may claim.
     */
    record Boost(Level level, String place, double strength) implements Action {
        public Boost {
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(place, "place");
            if (place.isBlank()) {
                throw new IllegalArgumentException("place must not be blank");
            }
            if (!(strength > 0.0 && strength < 1.0)) {
                throw new IllegalArgumentException("boost strength must be between 0 and 1 (exclusive), got " + strength);
            }
        }
    }

    /** Rule out every place at this level except the listed ones. places is non-empty. */
    record Restrict(Level level, List<String> places) implements Action {
        public Restrict {
            Objects.requireNonNull(level, "level");
            places = List.copyOf(places); // defensive copy; also rejects null elements
            if (places.isEmpty()) {
                throw new IllegalArgumentException("restrict needs at least one place");
            }
        }
    }

    /** Weaken some clues: new strength = strength * (1 - amount). amount is in (0, 1). */
    record Lower(LowerTarget target, double amount) implements Action {
        public Lower {
            Objects.requireNonNull(target, "target");
            if (!(amount > 0.0 && amount < 1.0)) {
                throw new IllegalArgumentException("lower amount must be between 0 and 1 (exclusive), got " + amount);
            }
        }
    }

    /** Don't let the answer go deeper than this level. */
    record StopAt(Level level) implements Action {
        public StopAt {
            Objects.requireNonNull(level, "level");
        }
    }

    /** Give no answer at all for this photo. */
    record Refuse() implements Action {
    }

    /** Which clues a {@link Lower} action weakens. */
    enum LowerTarget {
        /** The clues that point to different places in a contradiction. */
        DISAGREEING_CLUES,
        /** The map match the rule is about. */
        MATCH
    }
}
