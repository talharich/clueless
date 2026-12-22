package pk.clueless.verdict;

import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.geo.ScoredPlace;
import pk.clueless.stream.PhotoResult;

/**
 * The evidence report for one photo, in plain words: a one-line answer, then how each evidence
 * type voted, every clue, the rules that fired, the voter's notes and any warnings. Immutable.
 *
 * @param photoId  the photo's id; not null
 * @param headline the answer in one line, e.g. "Lahore, Punjab (city), agreed by TEXT and MAP";
 *                 not null
 * @param lines    the whole report, the headline first; sections with nothing in them are left
 *                 out. Not null, unmodifiable.
 */
public record EvidenceReport(String photoId, String headline, List<String> lines) {

    /**
     * Makes a report, copying the lines.
     *
     * @throws NullPointerException if an argument or line is null
     */
    public EvidenceReport {
        Objects.requireNonNull(photoId, "photoId must not be null");
        Objects.requireNonNull(headline, "headline must not be null");
        lines = List.copyOf(Objects.requireNonNull(lines, "lines must not be null"));
    }

    /**
     * Writes the report for a processed photo.
     *
     * @param result the photo's result; not null
     * @return the report; never null
     * @throws NullPointerException if result is null
     */
    public static EvidenceReport of(PhotoResult result) {
        Objects.requireNonNull(result, "result must not be null");
        Verdict v = result.verdict();
        String headline = headline(v);
        List<String> lines = new ArrayList<>();
        lines.add(headline);
        if (!v.votes().isEmpty()) {
            lines.add("Votes:");
            for (EvidenceType type : EvidenceType.values()) {
                List<ScoredPlace> votes = v.votes().getOrDefault(type, List.of());
                lines.add("  " + type + ": " + (votes.isEmpty() ? "no vote" : votesLine(votes)));
            }
        }
        shownBestGuess(result).ifPresent(g -> {
            lines.add("Best guess, not confirmed:");
            lines.add("  provinces: " + places(g.provinces()));
            lines.add("  districts: " + (g.districts().isEmpty() ? "none (no evidence at district level)"
                    : places(g.districts())));
        });
        List<String> clueLines = new ArrayList<>(shownClues(result).stream().map(EvidenceReport::clue).toList());
        int hidden = hiddenSignCount(result);
        if (hidden > 0) {
            clueLines.add("  (" + hidden + (hidden == 1 ? " other sign text not shown: it fired"
                    : " other sign texts not shown: they fired") + " no rule and matched nothing on the map)");
        }
        section(lines, "Clues:", clueLines);
        section(lines, "Rules fired:", result.firedRules());
        section(lines, "Notes:", v.explanation());
        section(lines, "Warnings:", result.warnings());
        return new EvidenceReport(result.photoId(), headline, lines);
    }

    /**
     * The clues a report may show: every clue except sign text that fired no rule and matched
     * nothing on the map, so names on posters and other text that played no part are left out. A
     * sign text is known by its source text (its own value if it has none); it is shown if that is
     * among the result's rule texts or is the source text of a map match.
     *
     * @param result the photo's result; not null
     * @return the clues to show, in the result's order; unmodifiable
     * @throws NullPointerException if result is null
     */
    public static List<Clue> shownClues(PhotoResult result) {
        Set<String> used = usedTexts(Objects.requireNonNull(result, "result must not be null"));
        return result.clues().stream()
                .filter(c -> c.kind() != ClueKind.SIGN_TEXT || used.contains(c.sourceText().orElse(c.value())))
                .toList();
    }

    /**
     * How many sign texts {@link #shownClues} leaves out.
     *
     * @param result the photo's result; not null
     * @return the number of clues left out, 0 or more
     * @throws NullPointerException if result is null
     */
    public static int hiddenSignCount(PhotoResult result) {
        return result.clues().size() - shownClues(result).size();
    }

    private static Set<String> usedTexts(PhotoResult result) {
        Set<String> used = new HashSet<>(result.ruleTexts());
        result.clues().stream().filter(c -> c.kind() == ClueKind.MAP_MATCH)
                .forEach(c -> c.sourceText().ifPresent(used::add));
        return used;
    }

    /**
     * The best guess to show for a result: its best guess if the vote did not lock (PARTIAL or
     * UNKNOWN), else empty. A best guess is never shown for a LOCKED or REFUSED photo.
     *
     * @param result the photo's result; not null
     * @return the best guess to show, labelled {@value BestGuess#LABEL} wherever it is shown
     * @throws NullPointerException if result is null
     */
    public static Optional<BestGuess> shownBestGuess(PhotoResult result) {
        Verdict.Status s = Objects.requireNonNull(result, "result must not be null").verdict().status();
        return s == Verdict.Status.PARTIAL || s == Verdict.Status.UNKNOWN ? result.bestGuess()
                : Optional.empty();
    }

    /** "Punjab 89%, Islamabad Capital Territory 9%". */
    private static String places(List<ScoredPlace> places) {
        return places.stream().map(p -> p.place() + " " + Math.round(p.share() * 100) + "%")
                .collect(Collectors.joining(", "));
    }

    /** "Punjab 95% > Lahore 90%"; places tied at one level are joined with "or". */
    private static String votesLine(List<ScoredPlace> votes) {
        Map<Level, List<String>> byLevel = new LinkedHashMap<>();
        for (ScoredPlace p : votes) {
            byLevel.computeIfAbsent(p.level(), k -> new ArrayList<>())
                    .add(p.place() + " " + Math.round(p.share() * 100) + "%");
        }
        return byLevel.values().stream().map(l -> String.join(" or ", l)).collect(Collectors.joining(" > "));
    }

    private static String headline(Verdict v) {
        return switch (v.status()) {
            case LOCKED -> {
                List<ScoredPlace> path = v.lockedPath();
                List<String> names = new ArrayList<>(path.stream().map(ScoredPlace::place).toList());
                java.util.Collections.reverse(names);
                yield String.join(", ", names) + " (" + level(path.get(path.size() - 1).level()) + "), agreed by "
                        + agreeing(v.agreeing());
            }
            case PARTIAL -> v.lockedPath().get(0).place() + ", not sure which city, agreed by "
                    + agreeing(v.agreeing());
            case UNKNOWN -> "Can't tell: no two kinds of evidence agree";
            case REFUSED -> "Refused: " + (v.explanation().isEmpty() ? "no reason given" : v.explanation().get(0));
        };
    }

    private static String agreeing(Set<EvidenceType> types) {
        List<String> names = types.stream().sorted().map(EvidenceType::name).toList();
        if (names.size() <= 1) {
            return String.join("", names);
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
    }

    private static String clue(Clue c) {
        StringBuilder s = new StringBuilder("  " + c.type() + " " + c.kind().name().toLowerCase(Locale.ROOT)
                .replace('_', ' ') + ": " + c.value());
        if (c.place().isPresent()) {
            s.append(" -> ").append(c.place().get()).append(" (").append(level(c.level().orElseThrow())).append(")");
        }
        s.append(" (strength ").append(String.format(Locale.ROOT, "%.2f", c.strength()));
        if (c.dataAgeYears().isPresent()) {
            s.append(String.format(Locale.ROOT, ", map data %.1f years old", c.dataAgeYears().getAsDouble()));
        }
        return s.append(")").toString();
    }

    private static String level(Level level) {
        return level.name().toLowerCase(Locale.ROOT);
    }

    private static void section(List<String> lines, String title, List<String> items) {
        if (!items.isEmpty()) {
            lines.add(title);
            items.forEach(i -> lines.add(i.startsWith("  ") ? i : "  " + i));
        }
    }
}
