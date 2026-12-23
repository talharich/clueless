package pk.clueless.app;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;

import pk.clueless.agents.LooksLikeAgent;
import pk.clueless.ml.ModelServerClient;
import pk.clueless.stream.PhotoPipeline;

/**
 * Where the system finds its data and rules, and how it runs. Immutable.
 *
 * @param dataDir      folder with places.json and features.jsonl from tools/build_data.py; not null
 * @param rulesDir     folder whose *.rules files are all loaded; not null
 * @param modelServer  base URL of the Python model server; not null
 * @param workers      photos processed at once, 1 or more
 * @param agentTimeout how long all agents together may take for one photo; positive
 * @param clock        gives "now", for the age of map data; not null
 * @param lookProvince whether the looks-like agent guesses the province; on by default, see
 *                     {@link LooksLikeAgent}
 * @param lookMinScore how sure that guess must be to become a clue, 0 to 1
 */
public record Settings(Path dataDir, Path rulesDir, URI modelServer, int workers, Duration agentTimeout,
                       Clock clock, boolean lookProvince, double lookMinScore) {

    /**
     * Makes settings.
     *
     * @throws NullPointerException     if an argument is null
     * @throws IllegalArgumentException if workers is below 1, the timeout is not positive, or
     *                                  lookMinScore is not from 0 to 1
     */
    public Settings {
        Objects.requireNonNull(dataDir, "dataDir must not be null");
        Objects.requireNonNull(rulesDir, "rulesDir must not be null");
        Objects.requireNonNull(modelServer, "modelServer must not be null");
        Objects.requireNonNull(agentTimeout, "agentTimeout must not be null");
        Objects.requireNonNull(clock, "clock must not be null");
        if (workers < 1) {
            throw new IllegalArgumentException("workers must be at least 1, got " + workers);
        }
        if (agentTimeout.isZero() || agentTimeout.isNegative()) {
            throw new IllegalArgumentException("agentTimeout must be positive, got " + agentTimeout);
        }
        if (!(lookMinScore >= 0 && lookMinScore <= 1)) {
            throw new IllegalArgumentException("lookMinScore must be from 0 to 1, got " + lookMinScore);
        }
    }

    /**
     * Makes settings with the looks-like province guess on, at its default cut-off.
     *
     * @throws NullPointerException     if an argument is null
     * @throws IllegalArgumentException if workers is below 1 or the timeout is not positive
     */
    public Settings(Path dataDir, Path rulesDir, URI modelServer, int workers, Duration agentTimeout, Clock clock) {
        this(dataDir, rulesDir, modelServer, workers, agentTimeout, clock, true, LooksLikeAgent.PROVINCE_MIN_SCORE);
    }

    /**
     * A copy with the looks-like province guess turned on or off.
     *
     * @param on whether the looks-like agent guesses the province
     * @return the new settings; never null
     */
    public Settings withLookProvince(boolean on) {
        return new Settings(dataDir, rulesDir, modelServer, workers, agentTimeout, clock, on, lookMinScore);
    }

    /**
     * A copy with another cut-off for the looks-like province guess.
     *
     * @param score how sure the guess must be to become a clue, 0 to 1
     * @return the new settings; never null
     * @throws IllegalArgumentException if score is not from 0 to 1
     */
    public Settings withLookMinScore(double score) {
        return new Settings(dataDir, rulesDir, modelServer, workers, agentTimeout, clock, lookProvince, score);
    }

    /**
     * The settings for running from the project folder: data/, rules/, the model server on its
     * default address, the pipeline's default workers and timeout, the system clock, and the
     * looks-like province guess on.
     *
     * @return the default settings; never null
     */
    public static Settings defaults() {
        return new Settings(Path.of("data"), Path.of("rules"), ModelServerClient.DEFAULT_BASE_URL,
                PhotoPipeline.DEFAULT_WORKERS, PhotoPipeline.DEFAULT_AGENT_TIMEOUT, Clock.systemUTC());
    }

    /**
     * A copy with another timeout, used both for all agents together on one photo and for each
     * call to the model server. A slow sign reader (Groq spaces its calls 20 s apart) needs more.
     *
     * @param timeout the new timeout; positive
     * @return the new settings; never null
     * @throws NullPointerException     if timeout is null
     * @throws IllegalArgumentException if timeout is not positive
     */
    public Settings withTimeout(Duration timeout) {
        return new Settings(dataDir, rulesDir, modelServer, workers, timeout, clock, lookProvince, lookMinScore);
    }

    /**
     * A copy with other values for the given fields; null keeps the current value.
     *
     * @return the new settings; never null
     * @throws IllegalArgumentException as for the constructor
     */
    public Settings with(Path dataDir, Path rulesDir, URI modelServer, Integer workers) {
        return new Settings(dataDir == null ? this.dataDir : dataDir, rulesDir == null ? this.rulesDir : rulesDir,
                modelServer == null ? this.modelServer : modelServer, workers == null ? this.workers : workers,
                agentTimeout, clock, lookProvince, lookMinScore);
    }
}
