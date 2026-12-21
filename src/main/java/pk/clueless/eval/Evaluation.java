package pk.clueless.eval;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.EvidenceType;
import pk.clueless.verdict.Verdict;

/**
 * How well the system did on a set of photos. Immutable.
 *
 * <p>Two kinds of score, so results can be compared both ways:
 * <ul>
 *   <li><b>Hierarchy:</b> of the photos answered (LOCKED or PARTIAL), how many have the right
 *       province; of the LOCKED ones, how many have the right city (district).</li>
 *   <li><b>Distance</b>, as published geolocation papers report it: the share of <i>all</i> photos
 *       whose answer is within 25, 200, 750 and 2500 km of the true spot, measured from the centre
 *       of the deepest place answered. A photo with no answer counts as a miss.</li>
 * </ul>
 *
 * @param outcomes one per photo, in the order scored; unmodifiable
 */
public record Evaluation(List<Outcome> outcomes) {

    /** The distance thresholds reported, in km. */
    public static final List<Integer> THRESHOLDS_KM = List.of(25, 200, 750, 2500);

    /**
     * How one photo went.
     *
     * @param id            the photo id
     * @param status        the verdict's status
     * @param answer        the deepest place answered; empty for UNKNOWN and REFUSED
     * @param answerLevel   that place's level; empty when there is no answer
     * @param provinceRight whether the province answered is the true one; empty with no answer
     * @param cityRight     whether the city answered is the true district; empty unless locked at
     *                      city level or deeper
     * @param distanceKm    from the answer's centre to the true spot; empty with no answer
     * @param truth         the ground truth
     * @param headline      the evidence report's headline
     * @param warnings      how many warnings the photo had
     * @param votes         for every evidence type, the deepest place it voted for, or "" if none
     * @param lookGuess     the place of the looks-like agent's strongest place guess, voted or not
     */
    public record Outcome(String id, Verdict.Status status, Optional<String> answer, Optional<Level> answerLevel,
                          Optional<Boolean> provinceRight, Optional<Boolean> cityRight, OptionalDouble distanceKm,
                          GroundTruth truth, String headline, int warnings, Map<EvidenceType, String> votes,
                          Optional<String> lookGuess) {
        /** @throws NullPointerException if an argument is null */
        public Outcome {
            Objects.requireNonNull(id);
            Objects.requireNonNull(status);
            Objects.requireNonNull(answer);
            Objects.requireNonNull(answerLevel);
            Objects.requireNonNull(provinceRight);
            Objects.requireNonNull(cityRight);
            Objects.requireNonNull(distanceKm);
            Objects.requireNonNull(truth);
            Objects.requireNonNull(headline);
            Objects.requireNonNull(lookGuess);
            votes = Map.copyOf(Objects.requireNonNull(votes));
        }
    }

    /**
     * Makes an evaluation, copying the outcomes.
     *
     * @throws NullPointerException if outcomes or an outcome is null
     */
    public Evaluation {
        outcomes = List.copyOf(Objects.requireNonNull(outcomes, "outcomes must not be null"));
    }

    /**
     * Whether a distance counts as within a threshold; the threshold itself counts.
     *
     * @param km        a distance in km
     * @param threshold the threshold in km
     * @return true if km &lt;= threshold
     */
    public static boolean isWithin(double km, int threshold) {
        return km <= threshold;
    }

    /** @return how many photos were scored */
    public int photos() {
        return outcomes.size();
    }

    /** @return the number of photos per status, every status present (0 if none); unmodifiable */
    public Map<Verdict.Status, Integer> byStatus() {
        Map<Verdict.Status, Integer> m = new EnumMap<>(Verdict.Status.class);
        for (Verdict.Status s : Verdict.Status.values()) {
            m.put(s, 0);
        }
        outcomes.forEach(o -> m.merge(o.status(), 1, Integer::sum));
        return Map.copyOf(m);
    }

    /** @return how many photos got an answer (LOCKED or PARTIAL) */
    public int answered() {
        return (int) outcomes.stream().filter(o -> o.answer().isPresent()).count();
    }

    /** @return how many answers name the true province */
    public int provinceRight() {
        return (int) outcomes.stream().filter(o -> o.provinceRight().orElse(false)).count();
    }

    /** @return how many photos were locked at city level or deeper */
    public int cityAnswers() {
        return (int) outcomes.stream().filter(o -> o.cityRight().isPresent()).count();
    }

    /** @return how many city answers name the true district */
    public int cityRight() {
        return (int) outcomes.stream().filter(o -> o.cityRight().orElse(false)).count();
    }

    /**
     * @param km a threshold in km
     * @return how many photos (of all) have an answer within km of the true spot
     */
    public int within(int km) {
        return (int) outcomes.stream()
                .filter(o -> o.distanceKm().isPresent() && isWithin(o.distanceKm().getAsDouble(), km)).count();
    }

    /** @return the median distance of the answered photos; empty if none was answered */
    public OptionalDouble medianKm() {
        double[] d = outcomes.stream().filter(o -> o.distanceKm().isPresent())
                .mapToDouble(o -> o.distanceKm().getAsDouble()).sorted().toArray();
        if (d.length == 0) {
            return OptionalDouble.empty();
        }
        return OptionalDouble.of(d.length % 2 == 1 ? d[d.length / 2] : (d[d.length / 2 - 1] + d[d.length / 2]) / 2);
    }

    /** @return the scores as plain lines; unmodifiable */
    public List<String> summary() {
        List<String> out = new ArrayList<>();
        int n = photos();
        Map<Verdict.Status, Integer> s = byStatus();
        out.add("photos: " + n);
        out.add("LOCKED " + s.get(Verdict.Status.LOCKED) + ", PARTIAL " + s.get(Verdict.Status.PARTIAL)
                + ", UNKNOWN " + s.get(Verdict.Status.UNKNOWN) + ", REFUSED " + s.get(Verdict.Status.REFUSED));
        out.add("answered: " + of(answered(), n));
        out.add("province right: " + of(provinceRight(), answered()).replace(" (", " answers ("));
        out.add("city right: " + of(cityRight(), cityAnswers()).replace(" (", " locked ("));
        for (int km : THRESHOLDS_KM) {
            out.add("within " + km + " km: " + of(within(km), n));
        }
        out.add("median distance of answers: " + (medianKm().isPresent()
                ? String.format(Locale.ROOT, "%.0f km", medianKm().getAsDouble()) : "no answers"));
        return List.copyOf(out);
    }

    private static String of(int k, int n) {
        return k + " of " + n + " (" + (n == 0 ? "-" : Math.round(100.0 * k / n) + "%") + ")";
    }
}
