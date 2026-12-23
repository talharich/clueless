package pk.clueless.eval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalDouble;

/**
 * Where one test or training photo was really taken. Only the evaluator reads these; the system
 * never sees them, or its answers would mean nothing. Immutable.
 *
 * @param id       the photo id; not blank
 * @param lat       latitude in [-90, 90]; there only when precision is GPS
 * @param lon       longitude in [-180, 180]; there only when precision is GPS
 * @param province  the province or territory in the place tree; not null
 * @param district  the district (CITY) in the place tree; not null
 * @param precision how exactly the place is known; not null
 */
public record GroundTruth(String id, OptionalDouble lat, OptionalDouble lon, String province, String district,
                          Precision precision) {

    /** How exactly a photo's true place is known. Only GPS photos can be scored on distance. */
    public enum Precision {
        /** Exact coordinates. */
        GPS,
        /** A part of a district, such as "Gulberg, Lahore". */
        AREA,
        /** Only the district. */
        DISTRICT
    }

    /**
     * Ground truth with exact coordinates.
     *
     * @throws NullPointerException     if a text argument is null
     * @throws IllegalArgumentException if id is blank or lat or lon is out of range
     */
    public GroundTruth(String id, double lat, double lon, String province, String district) {
        this(id, OptionalDouble.of(lat), OptionalDouble.of(lon), province, district, Precision.GPS);
    }

    /**
     * @throws NullPointerException     if an argument is null
     * @throws IllegalArgumentException if id is blank, lat or lon is out of range, or there are
     *                                  coordinates without precision GPS or the other way round
     */
    public GroundTruth {
        Objects.requireNonNull(lat, "lat");
        Objects.requireNonNull(lon, "lon");
        Objects.requireNonNull(precision, "precision");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(province, "province");
        Objects.requireNonNull(district, "district");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        if (lat.isPresent() != (precision == Precision.GPS) || lon.isPresent() != (precision == Precision.GPS)) {
            throw new IllegalArgumentException("lat and lon must be there for precision gps and only then, got " + lat
                    + ", " + lon + " with " + precision);
        }
        if (precision == Precision.GPS && !(Math.abs(lat.getAsDouble()) <= 90 && Math.abs(lon.getAsDouble()) <= 180)) {
            throw new IllegalArgumentException("lat/lon out of range: " + lat.getAsDouble() + ", " + lon.getAsDouble());
        }
    }

    /**
     * Reads ground-truth.csv as tools/fetch_photos.py and tools/import_photos.py write it. A missing or
     * empty precision means gps: files written before the column existed hold only gps photos.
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
                String precision = r.get("precision").isEmpty() ? "gps" : r.get("precision");
                GroundTruth t = new GroundTruth(r.get("id"), number(r.get("lat")), number(r.get("lon")),
                        r.get("province"), r.get("district"), Precision.valueOf(precision.toUpperCase(Locale.ROOT)));
                out.put(t.id(), t);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(file.getFileName() + " line " + r.line() + ": " + e.getMessage(), e);
            }
        }
        return Map.copyOf(out);
    }

    private static OptionalDouble number(String s) {
        return s.isEmpty() ? OptionalDouble.empty() : OptionalDouble.of(Double.parseDouble(s));
    }
}
