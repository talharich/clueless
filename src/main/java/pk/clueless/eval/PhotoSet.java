package pk.clueless.eval;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import pk.clueless.dto.Photo;

/**
 * The photos listed in photos.csv, as tools/fetch_photos.py writes it. The file has no location
 * columns, and {@link #photos} hands the system only an id and a file, never the source page or
 * title (a Wikimedia title often names the place). Immutable, so thread safe.
 *
 * @param entries every photo, sorted by id; unmodifiable
 */
public record PhotoSet(List<Entry> entries) {

    /**
     * One row of photos.csv.
     *
     * @param id       the photo id, e.g. mapillary-123; not blank
     * @param file     the photo file, resolved against the CSV's folder; not null
     * @param source   mapillary, wikimedia or incoming
     * @param licence  e.g. CC BY-SA 4.0
     * @param author   who took it, for credits
     * @param pageUrl  the photo's page at its source, for credits
     * @param captured when it was taken (yyyy-mm-dd) or ""
     * @param split    train (photos to develop on), test, or sign-label (see {@link #SPLITS})
     */
    public record Entry(String id, Path file, String source, String licence, String author, String pageUrl,
                        String captured, String split) {
        /** @throws NullPointerException if an argument is null; @throws IllegalArgumentException if id is blank */
        public Entry {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(file, "file");
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(licence, "licence");
            Objects.requireNonNull(author, "author");
            Objects.requireNonNull(pageUrl, "pageUrl");
            Objects.requireNonNull(captured, "captured");
            Objects.requireNonNull(split, "split");
            if (id.isBlank()) {
                throw new IllegalArgumentException("id must not be blank");
            }
        }
    }

    /**
     * The splits {@link #photos} accepts. sign-label holds photos whose true place was read off a sign in
     * the photo itself: they are scored on their own, never in the main numbers. There is no way to ask for two at once, so test photos never
     * slip into another run.
     */
    public static final List<String> SPLITS = List.of("train", "test", "sign-label");

    private static final List<String> COLUMNS = List.of("id", "file", "source", "licence", "author", "page_url",
            "captured", "split");

    /**
     * Makes a photo set, copying and sorting the entries by id.
     *
     * @throws NullPointerException if entries or an entry is null
     */
    public PhotoSet {
        List<Entry> sorted = new ArrayList<>(Objects.requireNonNull(entries, "entries must not be null"));
        sorted.forEach(e -> Objects.requireNonNull(e, "entries must not contain null"));
        sorted.sort(Comparator.comparing(Entry::id));
        entries = List.copyOf(sorted);
    }

    /**
     * Reads photos.csv.
     *
     * @param manifest the file; not null
     * @return the photo set; never null
     * @throws NullPointerException     if manifest is null
     * @throws IllegalArgumentException if the file is missing or unreadable or lacks a column
     */
    public static PhotoSet load(Path manifest) {
        Objects.requireNonNull(manifest, "manifest must not be null");
        if (!Files.isRegularFile(manifest)) {
            throw new IllegalArgumentException(manifest + " not found");
        }
        Path folder = manifest.toAbsolutePath().getParent();
        List<Entry> out = new ArrayList<>();
        for (Csv.Row r : Csv.read(manifest, COLUMNS)) {
            out.add(new Entry(r.get("id"), folder.resolve(r.get("file")), r.get("source"), r.get("licence"),
                    r.get("author"), r.get("page_url"), r.get("captured"), r.get("split")));
        }
        return new PhotoSet(out);
    }

    /**
     * The photos of one split, as the system sees them: id and file only.
     *
     * @param split one of {@link #SPLITS}
     * @param limit the most photos to return, 0 or more. When it is smaller than the split, the
     *              photos are a stable spread over the whole split (the lowest {@link #spreadKey}),
     *              not the first ids, which can cluster by source or district.
     * @return the photos, sorted by id; unmodifiable
     * @throws IllegalArgumentException if split is not one of {@link #SPLITS} or limit is negative
     */
    public List<Photo> photos(String split, int limit) {
        if (!SPLITS.contains(split)) {
            throw new IllegalArgumentException("split must be one of " + SPLITS + ", got " + split);
        }
        if (limit < 0) {
            throw new IllegalArgumentException("limit must not be negative");
        }
        return entries.stream().filter(e -> e.split().equals(split))
                .sorted(Comparator.comparing(PhotoSet::spreadKey)).limit(limit)
                .sorted(Comparator.comparing(Entry::id))
                .map(e -> new Photo(e.id(), e.file())).toList();
    }

    /**
     * Who took each photo, for keeping one uploader's photos together when scoring.
     *
     * @return the author by photo id, lower case with spaces collapsed; a photo with no author gets its
     *         own id; unmodifiable
     */
    public Map<String, String> uploaders() {
        Map<String, String> out = new HashMap<>();
        for (Entry e : entries) {
            String name = e.author().strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
            out.put(e.id(), name.isEmpty() ? e.id() : name);
        }
        return Map.copyOf(out);
    }

    /**
     * The order a limited sample is drawn in: the SHA-256 of the photo id, in hex. Stable across
     * runs and machines, and unrelated to source, district or capture order.
     *
     * @param e an entry; not null
     * @return 64 hex digits
     */
    public static String spreadKey(Entry e) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(e.id().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is always available", ex);
        }
    }
}
