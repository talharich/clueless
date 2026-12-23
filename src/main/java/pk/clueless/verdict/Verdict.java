package pk.clueless.verdict;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import pk.clueless.dto.EvidenceType;
import pk.clueless.geo.ScoredPlace;

/**
 * The final answer for one photo. Immutable: collections are copied when it is made.
 *
 * @param status      LOCKED, PARTIAL, UNKNOWN or REFUSED; not null
 * @param lockedPath  the agreed places from the province down to the lock level, with their
 *                    shares in the combined map; non-empty exactly when LOCKED or PARTIAL
 * @param votes       for each evidence type, the places it voted for, shallowest first (empty
 *                    list if it voted nowhere); not null
 * @param agreeing    the evidence types that agree at the lock level (on the province, when its only
 *                    city is the answer): at least two when LOCKED or PARTIAL, empty otherwise; not null
 * @param explanation plain lines for the evidence report; not null
 */
public record Verdict(Status status, List<ScoredPlace> lockedPath, Map<EvidenceType, List<ScoredPlace>> votes,
                      Set<EvidenceType> agreeing, List<String> explanation) {

    /** How far the answer got. */
    public enum Status {
        /** At least two evidence types agree at city level or deeper, or on a province with one city. */
        LOCKED,
        /** At least two evidence types agree, but only at province level. */
        PARTIAL,
        /** No two evidence types agree at any level. */
        UNKNOWN,
        /** A refuse rule fired; no answer is given. */
        REFUSED
    }

    /**
     * Makes a verdict, copying the collections.
     *
     * @throws NullPointerException     if any argument or element is null
     * @throws IllegalArgumentException if a LOCKED or PARTIAL verdict has no path or fewer than
     *                                  two agreeing types, or any other verdict has a path or
     *                                  agreeing types
     */
    public Verdict {
        Objects.requireNonNull(status, "status must not be null");
        lockedPath = List.copyOf(Objects.requireNonNull(lockedPath, "lockedPath must not be null"));
        Map<EvidenceType, List<ScoredPlace>> copy = new EnumMap<>(EvidenceType.class);
        Objects.requireNonNull(votes, "votes must not be null").forEach((k, v) -> copy.put(k, List.copyOf(v)));
        votes = Map.copyOf(copy);
        agreeing = Set.copyOf(Objects.requireNonNull(agreeing, "agreeing must not be null"));
        explanation = List.copyOf(Objects.requireNonNull(explanation, "explanation must not be null"));
        boolean answered = status == Status.LOCKED || status == Status.PARTIAL;
        if (answered && (lockedPath.isEmpty() || agreeing.size() < 2)) {
            throw new IllegalArgumentException(status + " needs a path and at least two agreeing types");
        }
        if (!answered && (!lockedPath.isEmpty() || !agreeing.isEmpty())) {
            throw new IllegalArgumentException(status + " has no path and no agreeing types");
        }
    }
}
