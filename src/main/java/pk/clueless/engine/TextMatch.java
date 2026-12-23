package pk.clueless.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Compares a sign's text with a map feature's name.
 *
 * <p><b>Normalising.</b> Lower case; dots and apostrophes are deleted ("H.B.L." becomes "hbl",
 * "McDonald's" becomes "mcdonalds"); every other character that is not a letter, mark or digit
 * becomes a space ("Al-Fatah" becomes "al fatah"); the text is split on spaces; and the
 * {@link #FILLER_WORDS} are dropped. Letters of every script are kept, so Urdu names compare too.
 *
 * <p><b>Similarity.</b> A soft version of the Dice coefficient over the two token lists A and B:
 * each token is paired with its most similar token on the other side, where two tokens score
 * {@code (longer length - edit distance) / longer length}, except that two different tokens of
 * fewer than {@link #MIN_FUZZY_LENGTH} letters score 0, and the score is
 * {@code (sum of best scores for A + sum of best scores for B) / (|A| + |B|)}. So identical token
 * lists score 1, word order does not matter, one typo in a long word costs little, and an
 * extra or missing word costs a lot. It is 0 if either side has no tokens.
 *
 * <p>Stateless, so safe to use from any thread.
 */
public final class TextMatch {

    /** The lowest similarity that counts as a match. */
    public static final double MATCH_THRESHOLD = 0.85;

    /** Words shorter than this must be equal to count at all; longer ones may differ a little. */
    public static final int MIN_FUZZY_LENGTH = 6;

    /** Words shops add to their names that say nothing about which shop it is. */
    public static final Set<String> FILLER_WORDS = Set.of("pvt", "ltd", "private", "limited", "shop", "store", "co",
            "company");

    private static final Pattern JOINERS = Pattern.compile("[.'’`]");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");

    private TextMatch() {
    }

    /**
     * Normalises a text into tokens, as described in the class comment.
     *
     * @param text any text; not null
     * @return the tokens in order, as an unmodifiable list; empty if nothing is left
     * @throws NullPointerException if text is null
     */
    public static List<String> tokens(String text) {
        Objects.requireNonNull(text, "text must not be null");
        String lower = JOINERS.matcher(text.toLowerCase(Locale.ROOT)).replaceAll("");
        List<String> out = new ArrayList<>();
        for (String t : SEPARATORS.split(lower)) {
            if (!t.isEmpty() && !FILLER_WORDS.contains(t)) {
                out.add(t);
            }
        }
        return List.copyOf(out);
    }

    /**
     * The normalised form of a text as one string, for counting where a name appears.
     *
     * @param text any text; not null
     * @return the tokens joined by single spaces; empty if there are none
     * @throws NullPointerException if text is null
     */
    public static String key(String text) {
        return String.join(" ", tokens(text));
    }

    /**
     * How alike two texts are, after normalising both.
     *
     * @param a a text; not null
     * @param b another text; not null
     * @return the similarity in [0, 1], the same whichever way round the texts are given
     * @throws NullPointerException if a or b is null
     */
    public static double similarity(String a, String b) {
        return similarity(tokens(a), tokens(b));
    }

    /**
     * How alike two already normalised token lists are.
     *
     * @param a tokens from {@link #tokens}; not null
     * @param b tokens from {@link #tokens}; not null
     * @return the similarity in [0, 1]; 0 if either list is empty
     * @throws NullPointerException if a or b is null
     */
    public static double similarity(List<String> a, List<String> b) {
        Objects.requireNonNull(a, "a must not be null");
        Objects.requireNonNull(b, "b must not be null");
        if (a.isEmpty() || b.isEmpty()) {
            return 0.0;
        }
        return (bestSum(a, b) + bestSum(b, a)) / (a.size() + b.size());
    }

    /**
     * Says whether a similarity is high enough to count as a match.
     *
     * @param similarity a value from {@link #similarity}
     * @return true if it is at least {@link #MATCH_THRESHOLD}
     */
    public static boolean isMatch(double similarity) {
        return similarity >= MATCH_THRESHOLD;
    }

    private static double bestSum(List<String> from, List<String> to) {
        double sum = 0.0;
        for (String x : from) {
            double best = 0.0;
            for (String y : to) {
                best = Math.max(best, tokenSimilarity(x, y));
                if (best == 1.0) {
                    break;
                }
            }
            sum += best;
        }
        return sum;
    }

    private static double tokenSimilarity(String x, String y) {
        if (x.equals(y)) {
            return 1.0;
        }
        int longer = Math.max(x.length(), y.length());
        if (longer < MIN_FUZZY_LENGTH) {
            return 0.0; // one letter in a short word makes another word: "kiran" is not "miran"
        }
        return (double) (longer - editDistance(x, y)) / longer;
    }

    /** Levenshtein distance: fewest single-character inserts, deletes and changes. */
    private static int editDistance(String x, String y) {
        int[] prev = new int[y.length() + 1];
        int[] cur = new int[y.length() + 1];
        for (int j = 0; j <= y.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= x.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= y.length(); j++) {
                int change = prev[j - 1] + (x.charAt(i - 1) == y.charAt(j - 1) ? 0 : 1);
                cur[j] = Math.min(change, Math.min(prev[j] + 1, cur[j - 1] + 1));
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[y.length()];
    }
}
