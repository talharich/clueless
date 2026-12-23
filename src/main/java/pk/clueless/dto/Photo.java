package pk.clueless.dto;

import java.nio.file.Path;
import java.util.Objects;

/**
 * One incoming photo. Immutable. The true location is never stored here.
 *
 * @param id   a unique id for the photo; not null or blank
 * @param file where the image file is; not null
 */
public record Photo(String id, Path file) {

    /**
     * Makes a photo.
     *
     * @throws NullPointerException     if id or file is null
     * @throws IllegalArgumentException if id is blank
     */
    public Photo {
        Objects.requireNonNull(id, "id must not be null");
        Objects.requireNonNull(file, "file must not be null");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
    }
}
