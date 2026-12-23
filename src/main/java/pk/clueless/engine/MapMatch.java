package pk.clueless.engine;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;

/**
 * What {@link OsmCandidateChecker} and {@link NationwideLookup} share: which clues are looked up,
 * how one sign is scored against one feature, and how a match becomes a MAP_MATCH clue.
 *
 * <p>Strength of a match = similarity * specificity * {@link #MAX_STRENGTH}, capped at
 * MAX_STRENGTH, where specificity = 1 / (number of cities in Pakistan where a feature has the
 * matched name). Stateless, so safe to use from any thread.
 */
final class MapMatch {

    /** The most a single map match can be trusted. */
    static final double MAX_STRENGTH = 0.95;

    private static final double DAYS_PER_YEAR = 365.25;

    private MapMatch() {
    }

    /**
     * A sign or landmark text from the photo, with its normalised tokens and the sign it was read
     * from (the clue's source text, else the text itself).
     */
    record Sign(ClueKind kind, String text, List<String> tokens, String source) {
        Sign {
            tokens = List.copyOf(tokens);
        }

        String key() {
            return String.join(" ", tokens);
        }
    }

    /** One feature that matched a sign, how well, and how strongly that points to its place. */
    record Match(Sign sign, Feature feature, double similarity, double strength) {
    }

    /**
     * The SIGN_TEXT and LANDMARK clues (never PLATE_CITY or any other kind), one per normalised
     * text (the first one wins), skipping
     * texts that normalise to nothing, texts with no letters (house numbers, prices) and texts
     * that name a nationwide brand, which says nothing about where the photo was taken.
     */
    static List<Sign> signs(List<Clue> clues, List<List<String>> brands) {
        Map<String, Sign> byKey = new LinkedHashMap<>();
        for (Clue c : clues) {
            if (c.kind() == ClueKind.SIGN_TEXT || c.kind() == ClueKind.LANDMARK) {
                Sign s = new Sign(c.kind(), c.value(), TextMatch.tokens(c.value()), c.sourceText().orElse(c.value()));
                if (!s.tokens().isEmpty() && hasLetter(s.key()) && !namesBrand(s.tokens(), brands)) {
                    byKey.putIfAbsent(s.key(), s);
                }
            }
        }
        return List.copyOf(byKey.values());
    }

    /** The normalised token lists of brand names, for {@link #signs}. */
    static List<List<String>> brandTokens(java.util.Set<String> brands) {
        return brands.stream().map(TextMatch::tokens).filter(t -> !t.isEmpty()).toList();
    }

    private static boolean hasLetter(String s) {
        return s.codePoints().anyMatch(Character::isLetter);
    }

    /** True if the brand's words appear one after another in the sign: "jazz" in "jazz franchise". */
    private static boolean namesBrand(List<String> sign, List<List<String>> brands) {
        for (List<String> b : brands) {
            for (int i = 0; i + b.size() <= sign.size(); i++) {
                if (sign.subList(i, i + b.size()).equals(b)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Scores a sign against one feature: its best text (name, Urdu name or brand) by similarity.
     *
     * @return the match, or empty if no text reaches {@link TextMatch#MATCH_THRESHOLD}
     */
    static Optional<Match> score(Sign sign, FeatureIndex.Indexed f, FeatureIndex index) {
        double bestSimilarity = -1;
        String bestKey = null;
        for (int i = 0; i < f.tokens().size(); i++) {
            double s = TextMatch.similarity(sign.tokens(), f.tokens().get(i));
            if (s > bestSimilarity) {
                bestSimilarity = s;
                bestKey = f.keys().get(i);
            }
        }
        if (bestKey == null || !TextMatch.isMatch(bestSimilarity)) {
            return Optional.empty();
        }
        int cities = Math.max(1, index.citiesWithKey(bestKey));
        double strength = Math.min(MAX_STRENGTH, bestSimilarity * (1.0 / cities) * MAX_STRENGTH);
        return Optional.of(new Match(sign, f.feature(), bestSimilarity, strength));
    }

    /** True if {@code a} is a better match than {@code b}: stronger, then more similar. */
    static boolean better(Match a, Match b) {
        if (a.strength() != b.strength()) {
            return a.strength() > b.strength();
        }
        return a.similarity() > b.similarity();
    }

    /** The best match for each sign among some features; signs with no match are left out. */
    static List<Match> bestPerSign(List<Sign> signs, List<FeatureIndex.Indexed> features, FeatureIndex index) {
        List<Match> out = new ArrayList<>();
        for (Sign sign : signs) {
            Match best = null;
            for (FeatureIndex.Indexed f : features) {
                Optional<Match> m = score(sign, f, index);
                if (m.isPresent() && (best == null || better(m.get(), best))) {
                    best = m.get();
                }
            }
            if (best != null) {
                out.add(best);
            }
        }
        return out;
    }

    /** What the clue says, e.g. {@code sign "GOURMET" matches Gourmet Bakers (shop=bakery)}. */
    static String describe(Match m) {
        String what = m.sign().kind() == ClueKind.LANDMARK ? "landmark" : "sign";
        return what + " \"" + m.sign().text() + "\"" + matches(m.feature());
    }

    private static String matches(Feature f) {
        return " matches " + f.name() + " (" + f.category() + ")";
    }

    /** True if a MAP_MATCH clue's text (see {@link #describe}) names this feature. */
    static boolean isAbout(Clue mapMatch, Feature f) {
        return mapMatch.value().endsWith(matches(f));
    }

    /** The MAP_MATCH clue for a match, pointing at {@code place}, naming the sign it came from. */
    static Clue clue(Match m, String place, Level level, Clock clock) {
        return new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH, describe(m), Optional.of(place), Optional.of(level),
                m.strength(), age(m.feature(), clock), Optional.of(m.sign().source()));
    }

    /** Years from the feature's last edit to now; 0 for an edit in the future; empty if unknown. */
    static OptionalDouble age(Feature f, Clock clock) {
        if (f.timestamp().isEmpty()) {
            return OptionalDouble.empty();
        }
        Instant now = clock.instant();
        Duration d = Duration.between(f.timestamp().get(), now);
        double years = d.isNegative() ? 0.0 : d.toSeconds() / (DAYS_PER_YEAR * 24 * 3600);
        return OptionalDouble.of(years);
    }
}
