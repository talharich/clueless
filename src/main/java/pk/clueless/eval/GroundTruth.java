package pk.clueless.eval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Where one test or training photo was really taken. Only the evaluator reads these; the system
 * never sees them, or its answers would mean nothing. Immutable.
 *
 * @param id       the photo id; not blank
 * @param lat      latitude in [-90, 90]
 * @param lon      longitude in [-180, 180]
 * @param province the province or territory in the place tree; not null
 * @param district the district (CITY) in the place tree; not null
 */
public record GroundTruth(String id, double lat, double lon, String province, String district) {

    /**
     * @throws NullPointerException     if a text argument is null
     * @throws IllegalArgumentException if id is blank or lat or lon is out of range
     */
    public GroundTruth {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(province, "province");
        Objects.requireNonNull(district, "district");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        if (!(lat >= -90 && lat <= 90) || !(lon >= -180 && lon <= 180)) {
            throw new IllegalArgumentException("lat/lon out of range: " + lat + ", " + lon);
        }
    }

    /**
     * Reads ground-truth.csv as tools/fetch_photos.py writes it.
     *
     * @param file the file; not null
     * @return the ground truth by photo id; unmodifiable
     * @throws NullPointerException     if file is null
     * @throws IllegalArgumentException if the file is missing, lacks a column, or a row is bad (the
     *                                  message gives the line)
     */
    public static Map<String, GroundTruth> load(Path file) {
        Objects.requireNonNull(file, "file must not be null");
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException(file + " not found");
        }
        Map<String, GroundTruth> out = new HashMap<>();
        for (Csv.Row r : Csv.read(file, java.util.List.of("id", "lat", "lon", "province", "district"))) {
            try {
                GroundTruth t = new GroundTruth(r.get("id"), Double.parseDouble(r.get("lat")),
                        Double.parseDouble(r.get("lon")), r.get("province"), r.get("district"));
                out.put(t.id(), t);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(file.getFileName() + " line " + r.line() + ": " + e.getMessage(), e);
            }
        }
        return Map.copyOf(out);
    }
}
