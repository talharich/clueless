package pk.clueless.dsl.ast;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The "when" part of a rule: one thing that must be true about a photo's clues.
 * Every condition is an immutable record. Text fields are never null or blank.
 */
public sealed interface Condition {

    /** A sign in the photo shows this exact text as whole words, e.g. "LESCO". */
    record SignShows(String text) implements Condition {
        public SignShows {
            text = requireText(text, "text");
        }
    }

    /**
     * Some text on a sign matches this regular expression, e.g. "[A-I]-[0-9]+".
     * The pattern is checked when the record is made, so a stored pattern always compiles.
     */
    record SignMatches(String regex) implements Condition {
        public SignMatches {
            regex = requireText(regex, "regex");
            Pattern.compile(regex); // throws PatternSyntaxException if invalid
        }
    }

    /** A sign shows this phone code, e.g. "042". */
    record SignHasCode(String code) implements Condition {
        public SignHasCode {
            code = requireText(code, "code");
        }
    }

    /** The main script on signs is this one, e.g. Sindhi. */
    record ScriptIs(String script) implements Condition {
        public ScriptIs {
            script = requireText(script, "script");
        }
    }

    /** The photo shows this known landmark, e.g. "Faisal Mosque". */
    record LandmarkIs(String name) implements Condition {
        public LandmarkIs {
            name = requireText(name, "name");
        }
    }

    /** The scene contains this thing, e.g. "canal" or "Orange Line train". */
    record SceneShows(String thing) implements Condition {
        public SceneShows {
            thing = requireText(thing, "thing");
        }
    }

    /** The whole scene is of this kind, e.g. private_house. */
    record SceneIs(String kind) implements Condition {
        public SceneIs {
            kind = requireText(kind, "kind");
        }
    }

    /** A map match was last updated more than this many years ago. years &gt;= 0. */
    record MatchAgeOver(int years) implements Condition {
        public MatchAgeOver {
            if (years < 0) {
                throw new IllegalArgumentException("years must be >= 0, got " + years);
            }
        }
    }

    /** Fewer than {@code count} evidence types agree at this level. count &gt;= 1. */
    record AgreeingEvidenceBelow(int count, Level level) implements Condition {
        public AgreeingEvidenceBelow {
            if (count < 1) {
                throw new IllegalArgumentException("count must be >= 1, got " + count);
            }
            Objects.requireNonNull(level, "level");
        }
    }

    /** Two or more strong clues point to different places at this level. */
    record CluesDisagree(Level level) implements Condition {
        public CluesDisagree {
            Objects.requireNonNull(level, "level");
        }
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
