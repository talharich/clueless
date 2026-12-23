package pk.clueless.engine;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import pk.clueless.dsl.ast.Condition;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.geo.PlaceTree;

/**
 * Decides whether one rule condition holds for a set of clues. All text comparisons ignore
 * case and surrounding spaces. Stateless, so safe to use from any thread.
 */
final class ConditionCheck {

    /** A clue at least this strong counts as "strong" for the disagree condition. */
    static final double STRONG = 0.7;

    /** A clue at least this strong may vote for its evidence type. */
    static final double VOTE = 0.5;

    private ConditionCheck() {
    }

    /**
     * Says whether a condition holds.
     *
     * @param condition the condition; not null
     * @param clues     the clues to check against; not null, no null elements; not modified
     * @param places    the place hierarchy, used to map places to a level; not null
     * @return true if the condition holds for these clues
     */
    static boolean holds(Condition condition, List<Clue> clues, PlaceTree places) {
        Optional<Predicate<Clue>> test = clueTest(condition);
        if (test.isPresent()) {
            return clues.stream().anyMatch(test.get());
        }
        return switch (condition) {
            case Condition.CluesDisagree c -> strongPlaces(clues, c.level(), places).size() >= 2;
            case Condition.AgreeingEvidenceBelow c -> agreeingCount(clues, c.level(), places) < c.count();
            default -> throw new AssertionError("no clue test for " + condition);
        };
    }

    /**
     * For a condition about single clues, the test one clue must pass for it to hold: the
     * condition holds exactly when some clue passes. Plate cities never pass a sign test: they
     * are PLATE_CITY clues, not SIGN_TEXT.
     *
     * @param condition the condition; not null
     * @return the test; empty for the two conditions about the clues as a whole (clues disagree,
     *         agreeing evidence below)
     */
    static Optional<Predicate<Clue>> clueTest(Condition condition) {
        return switch (condition) {
            case Condition.SignShows c -> value(ClueKind.SIGN_TEXT, v -> showsWord(v, norm(c.text())));
            case Condition.SignMatches c -> {
                Pattern p = pattern(c.regex());
                yield value(ClueKind.SIGN_TEXT, v -> p.matcher(v).find());
            }
            case Condition.SignHasCode c -> value(ClueKind.PHONE_CODE, v -> v.equals(norm(c.code())));
            case Condition.ScriptIs c -> value(ClueKind.SCRIPT, v -> v.equals(norm(c.script())));
            case Condition.LandmarkIs c -> value(ClueKind.LANDMARK, v -> v.equals(norm(c.name())));
            case Condition.SceneShows c -> value(ClueKind.SCENE_TAG, v -> v.equals(norm(c.thing())));
            case Condition.SceneIs c -> value(ClueKind.SCENE_KIND, v -> v.equals(norm(c.kind())));
            case Condition.MatchAgeOver c -> Optional.of(clue -> isOlderMatch(clue, c.years()));
            case Condition.CluesDisagree c -> Optional.empty();
            case Condition.AgreeingEvidenceBelow c -> Optional.empty();
        };
    }

    /**
     * True if the clue is a map match whose data is more than {@code years} old.
     * A match with no known age is not counted as old.
     */
    static boolean isOlderMatch(Clue clue, int years) {
        return clue.kind() == ClueKind.MAP_MATCH
                && clue.dataAgeYears().isPresent()
                && clue.dataAgeYears().getAsDouble() > years;
    }

    /**
     * True if {@code text} contains {@code words} as whole words, in any script: no letter, digit or
     * vowel mark directly before or after. So the village "کیل" is not found inside the name "شکیل".
     */
    private static boolean showsWord(String text, String words) {
        for (int at = text.indexOf(words); at >= 0; at = text.indexOf(words, at + 1)) {
            int end = at + words.length();
            if ((at == 0 || !inWord(text.codePointBefore(at)))
                    && (end == text.length() || !inWord(text.codePointAt(end)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean inWord(int c) {
        return Character.isLetterOrDigit(c) || Character.getType(c) == Character.NON_SPACING_MARK;
    }

    /** True if the clue is strong enough to take part in a disagreement. */
    static boolean isStrong(Clue clue) {
        return clue.strength() >= STRONG;
    }

    /** The place a clue points to, seen at the given level; empty if it can't be mapped there. */
    static Optional<String> placeAt(Clue clue, Level level, PlaceTree places) {
        return clue.place().flatMap(p -> places.ancestorAt(p, level));
    }

    /** The distinct places, at the given level, that strong clues point to. */
    static Set<String> strongPlaces(List<Clue> clues, Level level, PlaceTree places) {
        Set<String> found = new LinkedHashSet<>();
        for (Clue clue : clues) {
            if (isStrong(clue)) {
                placeAt(clue, level, places).ifPresent(found::add);
            }
        }
        return found;
    }

    /**
     * The largest number of evidence types that agree on one place at a level. Each type
     * votes with its strongest clue that names a place and has strength at least {@link #VOTE}
     * (the first one wins a tie); a vote that can't be mapped to the level is not counted.
     * Clues that name no place never count, not even when a rule gives them one ("LESCO" boosts
     * Lahore), so on real photos TEXT is not seen here. That is why no shipped rule uses this
     * condition to limit how deep an answer goes: the 2-of-3 vote does that, and it counts rules.
     */
    static int agreeingCount(List<Clue> clues, Level level, PlaceTree places) {
        Map<EvidenceType, Clue> strongestByType = new EnumMap<>(EvidenceType.class);
        for (Clue clue : clues) {
            if (clue.place().isPresent() && clue.strength() >= VOTE) {
                Clue best = strongestByType.get(clue.type());
                if (best == null || clue.strength() > best.strength()) {
                    strongestByType.put(clue.type(), clue);
                }
            }
        }
        Map<String, Integer> votes = new HashMap<>();
        for (Clue clue : strongestByType.values()) {
            placeAt(clue, level, places).ifPresent(p -> votes.merge(p, 1, Integer::sum));
        }
        return votes.values().stream().mapToInt(Integer::intValue).max().orElse(0);
    }

    private static Optional<Predicate<Clue>> value(ClueKind kind, Predicate<String> test) {
        return Optional.of(c -> c.kind() == kind && test.test(norm(c.value())));
    }

    /** Compiled "sign matches pattern" regexes, shared by every thread; see {@link #pattern}. */
    private static final Map<String, Pattern> PATTERNS = new ConcurrentHashMap<>();

    /**
     * The compiled pattern for a rule's regex, case ignored, compiled once. Thread safe: the cache
     * is a ConcurrentHashMap filled with computeIfAbsent, and Patterns are immutable. It holds at
     * most one entry per distinct regex in the loaded rules.
     */
    static Pattern pattern(String regex) {
        return PATTERNS.computeIfAbsent(regex,
                r -> Pattern.compile(r, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE));
    }

    private static String norm(String s) {
        return s.strip().toLowerCase(Locale.ROOT);
    }
}
