package pk.clueless.ml;

import java.util.Map;
import java.util.Objects;

/**
 * The model server's /health answer. Immutable.
 *
 * @param status "ok" when the server is up; not null
 * @param models which models are loaded, by name (for example clip, gemini); not null, copied
 */
public record ServerHealth(String status, Map<String, Boolean> models) {

    /** @throws NullPointerException if status is null */
    public ServerHealth {
        Objects.requireNonNull(status, "status must not be null");
        models = models == null ? Map.of() : Map.copyOf(models);
    }
}
