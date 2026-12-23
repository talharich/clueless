package pk.clueless.eval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.function.Predicate;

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
 *   <li><b>Distance</b>, as published geolocation papers report it: the share of all photos with exact
 *       coordinates (photos known only by area or district are left out, see {@link #located()})
 *       whose answer is within 25, 200, 750 and 2500 km of the true spot, measured from the centre
 *       of the deepest place answered. A photo with no answer counts as a miss.</li>
 *   <li><b>Best guess</b>, over <i>all</i> photos: how often the true province (district) is the
 *       best guess's first, or among its first three. A photo with no best guess (refused, or no
 *       evidence) counts as a miss. Shown next to always guessing the most common province among
 *       the photos scored.</li>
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
     * @param distanceKm    from the answer's centre to the true spot; empty with no answer or when the
     *                      true spot is known only by area or district
     * @param truth         the ground truth
     * @param headline      the evidence report's headline
     * @param warnings      how many warnings the photo had
     * @param votes         for every evidence type, the deepest place it voted for, or "" if none
     * @param lookGuess     the place of the looks-like agent's strongest place guess, voted or not
     * @param guessProvinces the best guess's provinces, most likely first; empty with no best guess
     * @param guessDistricts the best guess's districts, most likely first; empty with no best guess
     */
    public record Outcome(String id, Verdict.Status status, Optional<String> answer, Optional<Level> answerLevel,
                          Optional<Boolean> provinceRight, Optional<Boolean> cityRight, OptionalDouble distanceKm,
                          GroundTruth truth, String headline, int warnings, Map<EvidenceType, String> votes,
                          Optional<String> lookGuess, List<String> guessProvinces, List<String> guessDistricts) {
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
            guessProvinces = List.copyOf(Objects.requireNonNull(guessProvinces));
            guessDistricts = List.copyOf(Objects.requireNonNull(guessDistricts));
        }

        /** An outcome with no best guess. @throws NullPointerException if an argument is null */
        public Outcome(String id, Verdict.Status status, Optional<String> answer, Optional<Level> answerLevel,
                       Optional<Boolean> provinceRight, Optional<Boolean> cityRight, OptionalDouble distanceKm,
                       GroundTruth truth, String headline, int warnings, Map<EvidenceType, String> votes,
                       Optional<String> lookGuess) {
            this(id, status, answer, answerLevel, provinceRight, cityRight, distanceKm, truth, headline, warnings,
                    votes, lookGuess, List.of(), List.of());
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
     * @return how many photos (of the {@link #located()} ones) have an answer within km of the true spot
     */
    public int within(int km) {
        return (int) outcomes.stream()
                .filter(o -> o.distanceKm().isPresent() && isWithin(o.distanceKm().getAsDouble(), km)).count();
    }

    /** @return how many photos have exact coordinates, so can be scored on distance */
    public int located() {
        return (int) outcomes.stream().filter(o -> o.truth().precision() == GroundTruth.Precision.GPS).count();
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

    /**
     * Photos whose true province is among the best guess's first k provinces.
     *
     * @param k how many guesses count, 1 or more
     * @return the count over all photos; a photo with no best guess counts as a miss
     * @throws IllegalArgumentException if k is less than 1
     */
    public int guessProvinceRight(int k) {
        return (int) outcomes.stream().filter(o -> firstK(o.guessProvinces(), k).contains(o.truth().province())).count();
    }

    /**
     * Photos whose true district is among the best guess's first k districts.
     *
     * @param k how many guesses count, 1 or more
     * @return the count over all photos; a photo with no best guess counts as a miss
     * @throws IllegalArgumentException if k is less than 1
     */
    public int guessDistrictRight(int k) {
        return (int) outcomes.stream().filter(o -> firstK(o.guessDistricts(), k).contains(o.truth().district())).count();
    }

    /** @return the true province most of the photos are in (the first by name on a tie); empty with no photos */
    public Optional<String> mostCommonProvince() {
        Map<String, Integer> counts = new TreeMap<>();
        outcomes.forEach(o -> counts.merge(o.truth().province(), 1, Integer::sum));
        return counts.entrySet().stream().max(Map.Entry.<String, Integer>comparingByValue()
                .thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder()))).map(Map.Entry::getKey);
    }

    /** @return how many photos always guessing {@link #mostCommonProvince()} would get right */
    public int mostCommonProvinceRight() {
        return mostCommonProvince().map(p -> (int) outcomes.stream().filter(o -> o.truth().province().equals(p)).count())
                .orElse(0);
    }

    private static List<String> firstK(List<String> list, int k) {
        if (k < 1) {
            throw new IllegalArgumentException("k must be at least 1, got " + k);
        }
        return list.subList(0, Math.min(k, list.size()));
    }

    /**
     * The scores as plain lines. Every accuracy over all photos comes with its average over provinces
     * and a 95% range from resampling whole uploaders (see {@link Score}), next to the baseline of
     * always guessing the most common province.
     *
     * @param uploaders who took each photo, by photo id (see {@link PhotoSet#uploaders()}); not null
     * @return the lines; unmodifiable
     * @throws NullPointerException     if uploaders is null
     * @throws IllegalArgumentException if a scored photo has no uploader there
     */
    public List<String> summary(Map<String, String> uploaders) {
        Objects.requireNonNull(uploaders, "uploaders must not be null");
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
            out.add("within " + km + " km: " + of(within(km), located()));
        }
        if (located() < n) {
            out.add("left out of the distances: " + (n - located()) + " photos known only by area or district");
        }
        out.add("median distance of answers: " + (medianKm().isPresent()
                ? String.format(Locale.ROOT, "%.0f km", medianKm().getAsDouble()) : "no answers"));
        out.add("right province answered: " + score(uploaders, o -> o.provinceRight().orElse(false)));
        for (int k : List.of(1, 3)) {
            out.add("best guess, province top-" + k + ": "
                    + score(uploaders, o -> firstK(o.guessProvinces(), k).contains(o.truth().province())));
        }
        for (int k : List.of(1, 3)) {
            out.add("best guess, district top-" + k + ": "
                    + score(uploaders, o -> firstK(o.guessDistricts(), k).contains(o.truth().district())));
        }
        mostCommonProvince().ifPresent(p -> out.add("always guessing the most common province (" + p + "): "
                + score(uploaders, o -> o.truth().province().equals(p))));
        return List.copyOf(out);
    }

    private String score(Map<String, String> uploaders, Predicate<Outcome> right) {
        List<Score.Item> items = new ArrayList<>();
        for (Outcome o : outcomes) {
            String uploader = uploaders.get(o.id());
            if (uploader == null) {
                throw new IllegalArgumentException("no uploader for " + o.id());
            }
            items.add(new Score.Item(o.truth().province(), uploader, right.test(o)));
        }
        return Score.of(items).line();
    }

    private static String of(int k, int n) {
        return k + " of " + n + " (" + (n == 0 ? "-" : Math.round(100.0 * k / n) + "%") + ")";
    }
}
