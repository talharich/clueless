package pk.clueless.ml;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Talks to the Python model server over HTTP. Every reply is turned straight into an
 * immutable record. Images are read from disk and sent as base64 JSON; they are never logged.
 *
 * <p>Every failure (server unreachable, too slow, an error status, or a reply in the wrong
 * shape) becomes a {@link ModelServerException} with a plain message, so callers handle one
 * kind of error.
 *
 * <p>Thread safety: the only fields are final references to a {@link HttpClient}, which is
 * immutable and safe to share between threads, a configured {@link ObjectMapper}, which is
 * thread safe once configured and never reconfigured, and the immutable base URL and timeout.
 * So one client can be shared by every agent and worker thread.
 */
public final class ModelServerClient {

    /** Where the server listens unless told otherwise. */
    public static final URI DEFAULT_BASE_URL = URI.create("http://localhost:8765");

    /** How long one request may take unless told otherwise; matches the pipeline's agent timeout. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(20);

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final URI baseUrl;
    private final Duration timeout;
    private final HttpClient http;

    /** Makes a client for {@link #DEFAULT_BASE_URL} with {@link #DEFAULT_TIMEOUT}. */
    public ModelServerClient() {
        this(DEFAULT_BASE_URL, DEFAULT_TIMEOUT);
    }

    /**
     * Makes a client.
     *
     * @param baseUrl the server's address, such as http://localhost:8765; not null
     * @param timeout how long one request (connecting included) may take; positive
     * @throws NullPointerException     if an argument is null
     * @throws IllegalArgumentException if the timeout is not positive
     */
    public ModelServerClient(URI baseUrl, Duration timeout) {
        this.baseUrl = Objects.requireNonNull(baseUrl, "baseUrl must not be null");
        this.timeout = Objects.requireNonNull(timeout, "timeout must not be null");
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive, got " + timeout);
        }
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /**
     * Asks whether the server is up and which models it has loaded.
     *
     * @return the server's health; never null
     * @throws ModelServerException if the server can't be reached, is too slow, or answers badly
     */
    public ServerHealth health() throws ModelServerException {
        HttpRequest req = HttpRequest.newBuilder(resolve("/health")).timeout(timeout).GET().build();
        return parse(send(req, "/health"), new TypeReference<ServerHealth>() { }, "/health");
    }

    /**
     * Asks how likely the photo shows a private home.
     *
     * @param image the photo file; not null
     * @return the score; never null
     * @throws NullPointerException if image is null
     * @throws ModelServerException if the file can't be read, or the server can't be reached,
     *                              is too slow, or answers badly
     */
    public PrivateHouseResult privateHouse(Path image) throws ModelServerException {
        return post("/private-house", Map.of("image", encode(image)), new TypeReference<PrivateHouseResult>() { });
    }

    /**
     * Asks the server to read the signs in the photo.
     *
     * @param image the photo file; not null
     * @return what was read, already cleaned of plate numbers and phone numbers by the server
     * @throws NullPointerException if image is null
     * @throws ModelServerException as for {@link #privateHouse}
     */
    public SignReading readSigns(Path image) throws ModelServerException {
        return post("/read-signs", Map.of("image", encode(image)), new TypeReference<SignReading>() { });
    }

    /**
     * Scores how well each label describes the photo (zero-shot; the scores of one call add up to 1).
     *
     * @param image  the photo file; not null
     * @param labels the labels to score; not null, not empty, no null elements
     * @return one score per label, in the order sent, as an unmodifiable list
     * @throws NullPointerException     if image, labels or a label is null
     * @throws IllegalArgumentException if labels is empty
     * @throws ModelServerException     as for {@link #privateHouse}
     */
    public List<LabelScore> looksLike(Path image, List<String> labels) throws ModelServerException {
        Objects.requireNonNull(image, "image must not be null");
        List<String> copy = List.copyOf(Objects.requireNonNull(labels, "labels must not be null"));
        if (copy.isEmpty()) {
            throw new IllegalArgumentException("labels must not be empty");
        }
        return List.copyOf(post("/looks-like", Map.of("image", encode(image), "labels", copy),
                new TypeReference<List<LabelScore>>() { }));
    }

    /**
     * Asks the server's province model (StreetCLIP, zero-shot) how likely each province is.
     *
     * @param image the photo file; not null
     * @return one score per province, adding up to 1, as an unmodifiable list
     * @throws NullPointerException if image is null
     * @throws ModelServerException as for {@link #privateHouse}; with {@link ModelServerException#status()}
     *                              503 when the server has no province model, and 404 when the
     *                              server is too old to have the endpoint
     */
    public List<LabelScore> provinceScores(Path image) throws ModelServerException {
        Objects.requireNonNull(image, "image must not be null");
        return List.copyOf(post("/province-scores", Map.of("image", encode(image)),
                new TypeReference<List<LabelScore>>() { }));
    }

    private <T> T post(String path, Map<String, Object> body, TypeReference<T> type) throws ModelServerException {
        String json;
        try {
            json = JSON.writeValueAsString(body);
        } catch (JsonProcessingException e) {
            throw new ModelServerException("could not build the request for " + path, e);
        }
        HttpRequest req = HttpRequest.newBuilder(resolve(path)).timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
        return parse(send(req, path), type, path);
    }

    private String send(HttpRequest req, String path) throws ModelServerException {
        HttpResponse<String> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new ModelServerException("model server timed out after " + timeout.toMillis() + " ms on " + path, e);
        } catch (ConnectException e) {
            throw new ModelServerException("model server at " + baseUrl + " could not be reached", e);
        } catch (IOException e) {
            throw new ModelServerException("model server at " + baseUrl + " failed on " + path + ": " + e, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // keep the interrupt for whoever cancelled us
            throw new ModelServerException("interrupted while waiting for the model server", e);
        }
        if (resp.statusCode() / 100 != 2) {
            throw new ModelServerException("model server answered " + resp.statusCode() + " on " + path + ": "
                    + abbreviate(resp.body()), resp.statusCode());
        }
        return resp.body();
    }

    private static <T> T parse(String body, TypeReference<T> type, String path) throws ModelServerException {
        try {
            T value = JSON.readValue(body, type);
            if (value == null) {
                throw new ModelServerException("model server sent an empty reply on " + path);
            }
            return value;
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new ModelServerException("model server reply on " + path + " was not in the expected shape", e);
        }
    }

    private static String encode(Path image) throws ModelServerException {
        Objects.requireNonNull(image, "image must not be null");
        try {
            return Base64.getEncoder().encodeToString(Files.readAllBytes(image));
        } catch (IOException e) {
            throw new ModelServerException("could not read the photo file " + image.getFileName(), e);
        }
    }

    private URI resolve(String path) {
        String base = baseUrl.toString();
        return URI.create(base.endsWith("/") ? base.substring(0, base.length() - 1) + path : base + path);
    }

    /** Error bodies are short JSON from our own server; cut them off in case they are not. */
    private static String abbreviate(String s) {
        return s.length() <= 200 ? s : s.substring(0, 200) + "...";
    }
}
