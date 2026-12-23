package pk.clueless.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import pk.clueless.dto.EvidenceType;
import pk.clueless.eval.Evaluation;
import pk.clueless.eval.PhotoSet;

/** Writes one CSV line per evaluated photo, for looking at what went wrong. Stateless. */
final class EvaluationFile {

    static final List<String> COLUMNS = List.of("id", "source", "status", "answer", "level", "province_right",
            "city_right", "distance_km", "true_province", "true_district", "text_vote", "look_vote", "map_vote",
            "look_guess", "guess_provinces", "guess_districts", "warnings", "headline");

    private EvaluationFile() {
    }

    /**
     * Writes the per-photo results, replacing the file.
     *
     * @throws IOException if it cannot be written
     */
    static void write(Path file, Evaluation e, PhotoSet set) throws IOException {
        Map<String, PhotoSet.Entry> entries = set.entries().stream()
                .collect(Collectors.toMap(PhotoSet.Entry::id, Function.identity()));
        StringBuilder sb = new StringBuilder(String.join(",", COLUMNS)).append('\n');
        for (Evaluation.Outcome o : e.outcomes()) {
            PhotoSet.Entry entry = entries.get(o.id());
            List<String> row = List.of(o.id(), entry == null ? "" : entry.source(), o.status().name(),
                    o.answer().orElse(""), o.answerLevel().map(Enum::name).orElse(""),
                    o.provinceRight().map(String::valueOf).orElse(""), o.cityRight().map(String::valueOf).orElse(""),
                    o.distanceKm().isPresent() ? String.format(java.util.Locale.ROOT, "%.1f", o.distanceKm().getAsDouble()) : "",
                    o.truth().province(), o.truth().district(), o.votes().get(EvidenceType.TEXT),
                    o.votes().get(EvidenceType.LOOK), o.votes().get(EvidenceType.MAP), o.lookGuess().orElse(""),
                    String.join(";", o.guessProvinces()), String.join(";", o.guessDistricts()),
                    String.valueOf(o.warnings()), o.headline());
            sb.append(String.join(",", row.stream().map(EvaluationFile::field).toList())).append('\n');
        }
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, sb, StandardCharsets.UTF_8);
    }

    private static String field(String s) {
        return s.contains(",") || s.contains("\"") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
}
