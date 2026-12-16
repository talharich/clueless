package pk.clueless.dsl;

import java.util.Objects;

/**
 * A problem found in a rule file, with where it happened.
 *
 * @param line    the line number, 1 or more
 * @param column  the column, 0 or more
 * @param kind    SYNTAX if the text doesn't follow the grammar, MEANING if it parses but makes no sense
 * @param message a plain explanation for the person who wrote the rule
 */
public record RuleError(int line, int column, Kind kind, String message) {

    /** What sort of problem it is. */
    public enum Kind {
        SYNTAX,
        MEANING
    }

    public RuleError {
        if (line < 1) {
            throw new IllegalArgumentException("line must be >= 1, got " + line);
        }
        if (column < 0) {
            throw new IllegalArgumentException("column must be >= 0, got " + column);
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(message, "message");
    }

    @Override
    public String toString() {
        return "line " + line + ":" + column + " " + kind + " " + message;
    }
}
