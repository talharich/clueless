package pk.clueless.eval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.geo.FilePlaceTree;
import pk.clueless.geo.ScoredPlace;
import pk.clueless.stream.PhotoResult;
import pk.clueless.verdict.EvidenceReport;
import pk.clueless.verdict.Verdict;

/**
 * Scores the system's answers against the ground truth. See {@link Evaluation} for what is
 * measured. The only field is the immutable place tree, so one evaluator is safe to share.
 */
public final class Evaluator {

    private static final double EARTH_RADIUS_KM = 6371.0088;

    private final FilePlaceTree places;

    /**
     * Makes an evaluator.
     *
     * @param places the place tree the answers use, for the centres of answered places; not null
     * @throws NullPointerException if places is null
     */
    public Evaluator(FilePlaceTree places) {
        this.places = Objects.requireNonNull(places, "places must not be null");
    }

    /**
     * Scores answers.
     *
     * @param results the system's results; not null, no null elements
     * @param truth   the ground truth by photo id; not null; must have every result's photo
     * @return the evaluation, outcomes in the order of results; never null
     * @throws NullPointerException     if an argument or element is null
     * @throws IllegalArgumentException if a result has no ground truth
     */
    public Evaluation score(List<PhotoResult> results, Map<String, GroundTruth> truth) {
        Objects.requireNonNull(results, "results must not be null");
        Objects.requireNonNull(truth, "truth must not be null");
        List<Evaluation.Outcome> out = new ArrayList<>();
        for (PhotoResult r : results) {
            GroundTruth t = truth.get(Objects.requireNonNull(r, "results must not contain null").photoId());
            if (t == null) {
                throw new IllegalArgumentException("no ground truth for " + r.photoId());
            }
            out.add(outcome(r, t));
        }
        return new Evaluation(out);
    }

    private Evaluation.Outcome outcome(PhotoResult r, GroundTruth t) {
        Verdict v = r.verdict();
        List<ScoredPlace> path = v.lockedPath();
        String headline = EvidenceReport.of(r).headline();
        Map<EvidenceType, String> votes = new EnumMap<>(EvidenceType.class);
        for (EvidenceType type : EvidenceType.values()) {
            List<ScoredPlace> mine = v.votes().getOrDefault(type, List.of());
            votes.put(type, mine.isEmpty() ? "" : mine.get(mine.size() - 1).place());
        }
        Optional<String> lookGuess = r.clues().stream()
                .filter(c -> c.type() == EvidenceType.LOOK && c.kind() == ClueKind.PLACE_GUESS && c.place().isPresent())
                .max(Comparator.comparingDouble(Clue::strength)).flatMap(Clue::place);
        List<String> guessProvinces = r.bestGuess().map(g -> g.provinces().stream().map(ScoredPlace::place).toList())
                .orElse(List.of());
        List<String> guessDistricts = r.bestGuess().map(g -> g.districts().stream().map(ScoredPlace::place).toList())
                .orElse(List.of());
        if (path.isEmpty()) {
            return new Evaluation.Outcome(r.photoId(), v.status(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty(), OptionalDouble.empty(), t, headline, r.warnings().size(), votes, lookGuess,
                    guessProvinces, guessDistricts);
        }
        ScoredPlace deepest = path.get(path.size() - 1);
        Optional<Boolean> provinceRight = Optional.of(path.get(0).place().equals(t.province()));
        Optional<Boolean> cityRight = path.stream().filter(p -> p.level() == Level.CITY).findFirst()
                .map(p -> p.place().equals(t.district()));
        OptionalDouble km = t.precision() != GroundTruth.Precision.GPS ? OptionalDouble.empty()
                : places.centroid(deepest.place()).map(c -> OptionalDouble.of(
                        distanceKm(c[0], c[1], t.lat().getAsDouble(), t.lon().getAsDouble()))).orElse(OptionalDouble.empty());
        return new Evaluation.Outcome(r.photoId(), v.status(), Optional.of(deepest.place()),
                Optional.of(deepest.level()), provinceRight, cityRight, km, t, headline, r.warnings().size(), votes,
                lookGuess, guessProvinces, guessDistricts);
    }

    /**
     * The great-circle distance between two points (haversine, mean Earth radius).
     *
     * @return the distance in km, 0 or more
     */
    public static double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = p2 - p1;
        double dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * EARTH_RADIUS_KM * Math.asin(Math.min(1.0, Math.sqrt(a)));
    }
}
