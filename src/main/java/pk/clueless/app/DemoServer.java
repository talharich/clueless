package pk.clueless.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.engine.Feature;
import pk.clueless.geo.FilePlaceTree;
import pk.clueless.geo.ScoredPlace;
import pk.clueless.stream.PhotoResult;
import pk.clueless.verdict.BestGuess;
import pk.clueless.verdict.EvidenceReport;
import pk.clueless.verdict.Verdict;
import pk.clueless.verdict.Voter;

/**
 * The demo web page: a local HTTP server (JDK built-in, no extra libraries) that serves one page
 * and one API call.
 * <ul>
 *   <li>{@code GET /}: the page (resources/demo/index.html).</li>
 *   <li>{@code POST /api/locate}: the request body is one photo (JPEG or PNG bytes). The photo is
 *       written to a temporary file, located, and the file is deleted again. The answer is JSON:
 *       status, headline, the locked path with each place's centre, every vote, the spot of the
 *       strongest map match (mapMatch, if there is one to show), every clue, the
 *       rules fired, notes, warnings and the full evidence report. 400 for an empty body, 413 for
 *       one larger than the limit, 405 for another method, 500 with {"error": ...} if locating
 *       fails.</li>
 *   <li>{@code GET /api/examples} and {@code GET /examples/NAME}: the example photos to click on, if
 *       the server was given any (see {@link Examples}), and one such photo. 404 for any other name.</li>
 * </ul>
 * It listens on 127.0.0.1 only, so the photos you try never leave your machine (apart from what
 * the model server itself sends to its sign reader).
 *
 * <h2>Thread safety</h2>
 * Requests are handled on a small fixed pool. The only shared state is final: the locator (which
 * must be thread safe; {@link Clueless} is), the map feature finder (also thread safe), the immutable place tree and examples, the JSON mapper (thread
 * safe once configured) and an AtomicInteger for upload ids. Each request's photo file is its own.
 */
public final class DemoServer implements AutoCloseable {

    /** Locates one photo; must be safe to call from several threads. */
    @FunctionalInterface
    public interface Locator {
        /**
         * @param photo the uploaded photo; its file exists while this runs
         * @return the result; never null
         */
        PhotoResult locate(Photo photo);
    }

    /** The largest photo accepted unless told otherwise: 15 MB. */
    public static final long DEFAULT_MAX_UPLOAD = 15L * 1024 * 1024;

    /** What the page calls the example photos. */
    static final String EXAMPLES_LABEL = "examples, not results";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final ExecutorService pool;
    private final Locator locator;
    private final FilePlaceTree places;
    private final long maxUpload;
    private final Examples examples;
    private final Function<Clue, Optional<Feature>> onMap;
    private final AtomicInteger uploads = new AtomicInteger();

    private DemoServer(HttpServer server, ExecutorService pool, Locator locator, FilePlaceTree places,
                       long maxUpload, Examples examples, Function<Clue, Optional<Feature>> onMap) {
        this.server = server;
        this.pool = pool;
        this.locator = locator;
        this.places = places;
        this.maxUpload = maxUpload;
        this.examples = examples;
        this.onMap = onMap;
    }

    /**
     * Starts the server with no example photos; see the other {@code start}.
     *
     * @throws NullPointerException     if locator or places is null
     * @throws IllegalArgumentException if port is outside 0..65535 or maxUpload is not positive
     * @throws IOException              if the port cannot be opened
     */
    public static DemoServer start(Locator locator, FilePlaceTree places, int port, long maxUpload)
            throws IOException {
        return start(locator, places, port, maxUpload, Examples.none());
    }

    /**
     * Starts the server.
     *
     * @param locator   locates an uploaded photo; not null, thread safe
     * @param places    the place tree, for the centres of the places in an answer; not null
     * @param port      the port on 127.0.0.1; 0 picks a free one
     * @param maxUpload the largest photo accepted, in bytes; positive
     * @param examples  the example photos the page offers; not null
     * @return the running server; close it to stop it
     * @throws NullPointerException     if locator, places or examples is null
     * @throws IllegalArgumentException if port is outside 0..65535 or maxUpload is not positive
     * @throws IOException              if the port cannot be opened
     */
    public static DemoServer start(Locator locator, FilePlaceTree places, int port, long maxUpload,
                                   Examples examples) throws IOException {
        return start(locator, places, port, maxUpload, examples, clue -> Optional.empty());
    }

    /**
     * Starts the server, able to show where a map match is on the map.
     *
     * @param locator   locates an uploaded photo; not null, thread safe
     * @param places    the place tree, for the centres of the places in an answer; not null
     * @param port      the port on 127.0.0.1; 0 picks a free one
     * @param maxUpload the largest photo accepted, in bytes; positive
     * @param examples  the example photos the page offers; not null
     * @param onMap     finds the map feature a MAP_MATCH clue is about, or empty; not null, thread safe
     * @return the running server; close it to stop it
     * @throws NullPointerException     if locator, places, examples or onMap is null
     * @throws IllegalArgumentException if port is outside 0..65535 or maxUpload is not positive
     * @throws IOException              if the port cannot be opened
     */
    public static DemoServer start(Locator locator, FilePlaceTree places, int port, long maxUpload,
                                   Examples examples, Function<Clue, Optional<Feature>> onMap) throws IOException {
        Objects.requireNonNull(onMap, "onMap must not be null");
        Objects.requireNonNull(examples, "examples must not be null");
        Objects.requireNonNull(locator, "locator must not be null");
        Objects.requireNonNull(places, "places must not be null");
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be in 0..65535, got " + port);
        }
        if (maxUpload <= 0) {
            throw new IllegalArgumentException("maxUpload must be positive, got " + maxUpload);
        }
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        AtomicInteger n = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "clueless-web-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        DemoServer s = new DemoServer(http, pool, locator, places, maxUpload, examples, onMap);
        http.createContext("/", s::handle);
        http.setExecutor(pool);
        http.start();
        return s;
    }

    /**
     * The address the server listens on.
     *
     * @return e.g. http://127.0.0.1:8080/; never null
     */
    public URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    /** Stops the server and its threads. Safe to call twice. */
    @Override
    public void close() {
        server.stop(0);
        pool.shutdownNow();
    }

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            String path = ex.getRequestURI().getPath();
            if (path.equals("/") || path.equals("/index.html")) {
                page(ex);
            } else if (path.equals("/api/locate")) {
                if (!ex.getRequestMethod().equals("POST")) {
                    ex.getResponseHeaders().add("Allow", "POST");
                    json(ex, 405, Map.of("error", "use POST with the photo as the body"));
                } else {
                    locate(ex);
                }
            } else if (path.equals("/api/examples")) {
                json(ex, 200, Map.of("label", EXAMPLES_LABEL, "examples", examples.all()));
            } else if (path.startsWith("/examples/") && examples.file(path.substring(10)).isPresent()) {
                send(ex, 200, path.toLowerCase(java.util.Locale.ROOT).endsWith(".png") ? "image/png" : "image/jpeg",
                        Files.readAllBytes(examples.file(path.substring(10)).get()));
            } else {
                json(ex, 404, Map.of("error", "not found: " + path));
            }
        }
    }

    private void page(HttpExchange ex) throws IOException {
        try (InputStream in = DemoServer.class.getResourceAsStream("/demo/index.html")) {
            if (in == null) {
                json(ex, 500, Map.of("error", "demo page missing from the build"));
                return;
            }
            send(ex, 200, "text/html; charset=utf-8", in.readAllBytes());
        }
    }

    private void locate(HttpExchange ex) throws IOException {
        byte[] body;
        try (InputStream in = ex.getRequestBody()) {
            body = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxUpload + 1));
        }
        if (body.length == 0) {
            json(ex, 400, Map.of("error", "the request body must be a photo"));
            return;
        }
        if (body.length > maxUpload) {
            json(ex, 413, Map.of("error", "photo larger than " + maxUpload + " bytes"));
            return;
        }
        String type = ex.getRequestHeaders().getFirst("Content-Type");
        String suffix = type != null && type.contains("png") ? ".png" : ".jpg";
        int status = 200;
        Object answer;
        Path file = Files.createTempFile("clueless-upload-", suffix);
        try {
            Files.write(file, body);
            answer = answer(locator.locate(new Photo("upload-" + uploads.incrementAndGet(), file)));
        } catch (RuntimeException e) {
            status = 500;
            answer = Map.of("error", "locating failed: " + e.getMessage());
        } finally {
            Files.deleteIfExists(file);
        }
        json(ex, status, answer); // only now, so the photo is already gone when the answer arrives
    }

    private Map<String, Object> answer(PhotoResult r) {
        Verdict v = r.verdict();
        EvidenceReport report = EvidenceReport.of(r);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("photoId", r.photoId());
        out.put("status", v.status().name());
        out.put("headline", report.headline());
        out.put("path", v.lockedPath().stream().map(this::place).toList());
        Map<String, Object> votes = new LinkedHashMap<>();
        for (EvidenceType t : EvidenceType.values()) {
            votes.put(t.name(), v.votes().getOrDefault(t, List.of()).stream().map(this::place).toList());
        }
        out.put("votes", votes);
        out.put("agreeing", v.agreeing().stream().sorted().map(Enum::name).toList());
        EvidenceReport.shownBestGuess(r).ifPresent(g -> {
            Map<String, Object> guess = new LinkedHashMap<>();
            guess.put("label", BestGuess.LABEL);
            guess.put("provinces", g.provinces().stream().map(this::place).toList());
            guess.put("districts", g.districts().stream().map(this::place).toList());
            out.put("bestGuess", guess);
        });
        mapMatch(r).ifPresent(f -> out.put("mapMatch", Map.of("name", f.name(), "lat", f.lat(), "lon", f.lon())));
        out.put("clues", EvidenceReport.shownClues(r).stream().map(DemoServer::clue).toList());
        out.put("hiddenSigns", EvidenceReport.hiddenSignCount(r));
        out.put("fired", r.firedRules());
        out.put("notes", v.explanation());
        out.put("warnings", r.warnings());
        out.put("report", report.lines());
        return out;
    }

    /**
     * The feature of the strongest map match that is strong enough to vote and, if there is an answer,
     * lies inside it. Matches whose feature can't be told for sure are passed over.
     */
    private Optional<Feature> mapMatch(PhotoResult r) {
        List<ScoredPlace> path = r.verdict().lockedPath();
        return r.clues().stream()
                .filter(c -> c.kind() == ClueKind.MAP_MATCH && c.strength() >= Voter.VOTE_MIN_STRENGTH)
                .filter(c -> path.isEmpty() || places.ancestorAt(c.place().orElse(""), path.get(path.size() - 1).level())
                        .filter(path.get(path.size() - 1).place()::equals).isPresent())
                .sorted(Comparator.comparingDouble(Clue::strength).reversed())
                .map(onMap).flatMap(Optional::stream).findFirst();
    }

    private Map<String, Object> place(ScoredPlace p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("place", p.place());
        m.put("level", p.level().name());
        m.put("share", p.share());
        places.centroid(p.place()).ifPresent(c -> {
            m.put("lat", c[0]);
            m.put("lon", c[1]);
        });
        return m;
    }

    private static Map<String, Object> clue(Clue c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", c.type().name());
        m.put("kind", c.kind().name());
        m.put("value", c.value());
        c.place().ifPresent(p -> m.put("place", p));
        c.level().ifPresent(l -> m.put("level", l.name()));
        m.put("strength", c.strength());
        if (c.dataAgeYears().isPresent()) {
            m.put("ageYears", c.dataAgeYears().getAsDouble());
        }
        return m;
    }

    private static void json(HttpExchange ex, int status, Object body) throws IOException {
        send(ex, status, "application/json; charset=utf-8", JSON.writeValueAsBytes(body));
    }

    private static void send(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(body);
        }
    }
}
