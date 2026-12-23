package pk.clueless.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The photos the demo page offers to click on: a folder with the photos and an
 * {@value #LIST_FILE} that says what each one shows. They are examples picked to show different
 * behaviours, never results. The system is given only the photo, not its title or true place.
 *
 * <p>Immutable, so safe to share between request threads: a final path and an unmodifiable list of
 * records.
 */
public final class Examples {

    /** The list in the examples folder: a JSON array of {@link Example}s. */
    public static final String LIST_FILE = "examples.json";

    /**
     * One example photo.
     *
     * @param file  the photo's file name in the folder; not blank
     * @param title a few words shown under it; not blank
     * @param shows which behaviour it was picked for; not blank
     * @param truth where it was really taken, shown only beside the finished answer; not blank
     */
    public record Example(String file, String title, String shows, String truth) {
        /** @throws IllegalArgumentException if a field is missing or blank */
        public Example {
            for (String s : new String[] {file, title, shows, truth}) {
                if (s == null || s.isBlank()) {
                    throw new IllegalArgumentException("every example needs a file, title, shows and truth");
                }
            }
        }
    }

    private final Path folder;
    private final List<Example> all;

    private Examples(Path folder, List<Example> all) {
        this.folder = folder;
        this.all = List.copyOf(all);
    }

    /** @return no examples at all; never null */
    public static Examples none() {
        return new Examples(Path.of(""), List.of());
    }

    /**
     * Reads a folder of examples.
     *
     * @param folder the folder with {@value #LIST_FILE} and the photos; not null
     * @return the examples, in the list's order; never null
     * @throws NullPointerException     if folder is null
     * @throws IllegalArgumentException if the list is missing or not in the expected shape, or a
     *                                  photo is listed twice, is not a plain .jpg, .jpeg or .png name,
     *                                  or is not in the folder
     */
    public static Examples load(Path folder) {
        Path list = Objects.requireNonNull(folder, "folder must not be null").resolve(LIST_FILE);
        List<Example> all;
        try {
            all = new ObjectMapper().readValue(Files.readAllBytes(list), new TypeReference<List<Example>>() { });
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot read the examples in " + list + ": " + e.getMessage(), e);
        }
        Set<String> names = new HashSet<>();
        for (Example e : all) {
            boolean plain = e.file().toLowerCase(Locale.ROOT).matches("[\\w.-]+\\.(jpe?g|png)");
            if (!plain || !names.add(e.file()) || !Files.isRegularFile(folder.resolve(e.file()))) {
                throw new IllegalArgumentException(list + ": " + e.file()
                        + " must be a .jpg or .png in that folder, listed once");
            }
        }
        return new Examples(folder, all);
    }

    /** @return the examples in order; unmodifiable */
    public List<Example> all() {
        return all;
    }

    /**
     * The file of a listed example.
     *
     * @param name a file name
     * @return its path, or empty if no example has that name (so nothing else in the folder is served)
     */
    public Optional<Path> file(String name) {
        return all.stream().filter(e -> e.file().equals(name)).findFirst().map(e -> folder.resolve(e.file()));
    }
}
