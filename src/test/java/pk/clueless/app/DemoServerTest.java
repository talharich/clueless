package pk.clueless.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.engine.Feature;
import pk.clueless.geo.FilePlaceTree;
import pk.clueless.geo.ScoredPlace;
import pk.clueless.stream.PhotoResult;
import pk.clueless.verdict.Verdict;

/**
 * Tests for the demo web server, with a fake locator.
 *
 * Partitions: page | locate (image, empty body, too big, wrong method, locator fails) | unknown path
 * | uploaded file is deleted afterwards | example photos (none, listed with their label, the photo itself,
 * one that is not listed)
 * | where a map match is on the map: strong enough to vote and just below, strongest of several, not found
 * on the map, outside the answer, refused to guess for a clue that is no map match
 */
@Timeout(20)
class DemoServerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<Path> seen = new CopyOnWriteArrayList<>();
    private DemoServer server;

    private static FilePlaceTree tree() {
        try {
            return FilePlaceTree.load(Path.of(DemoServerTest.class.getResource("/places/small-places.json").toURI()));
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    private static PhotoResult lahore(String id) {
        ScoredPlace punjab = new ScoredPlace("Punjab", Level.PROVINCE, 0.95);
        ScoredPlace lahore = new ScoredPlace("Lahore", Level.CITY, 0.9);
        Verdict v = new Verdict(Verdict.Status.LOCKED, List.of(punjab, lahore),
                Map.of(EvidenceType.TEXT, List.of(punjab, lahore), EvidenceType.MAP, List.of(punjab, lahore)),
                Set.of(EvidenceType.TEXT, EvidenceType.MAP), List.of("TEXT and MAP agree"));
        Clue sign = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "Gourmet Bakers", Optional.empty(),
                Optional.empty(), 0.9, OptionalDouble.empty());
        return new PhotoResult(id, v, List.of(), List.of("when sign has code 042"), List.of(sign), Optional.empty(),
                Set.of("Gourmet Bakers"));
    }

    @Test
    void signTextThatFiredNothingIsNotSent() throws Exception {
        Clue name = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "Malik Shakeel Ahmed", Optional.empty(),
                Optional.empty(), 0.9, OptionalDouble.empty());
        start(photo -> {
            PhotoResult r = lahore(photo.id());
            List<Clue> clues = new java.util.ArrayList<>(r.clues());
            clues.add(name);
            return new PhotoResult(r.photoId(), r.verdict(), r.warnings(), r.firedRules(), clues, r.bestGuess(),
                    r.ruleTexts());
        });
        String body = post("/api/locate", new byte[] {(byte) 0xff, (byte) 0xd8, 1}).body();
        assertFalse(body.contains("Malik"), body);
        assertEquals(1, JSON.readTree(body).get("hiddenSigns").asInt());
    }

    private static PhotoResult unknownWithGuess(String id) {
        Verdict v = new Verdict(Verdict.Status.UNKNOWN, List.of(), Map.of(), Set.of(), List.of("no two agree"));
        pk.clueless.verdict.BestGuess g = new pk.clueless.verdict.BestGuess(
                List.of(new ScoredPlace("Punjab", Level.PROVINCE, 0.7)), List.of(new ScoredPlace("Lahore", Level.CITY, 0.4)));
        return new PhotoResult(id, v, List.of(), List.of(), List.of(), Optional.of(g));
    }

    @Test
    void unknownAnswerCarriesTheLabelledBestGuess() throws Exception {
        start(photo -> unknownWithGuess(photo.id()));
        JsonNode j = JSON.readTree(post("/api/locate", new byte[] {(byte) 0xff, (byte) 0xd8, 1}).body());
        assertEquals("UNKNOWN", j.get("status").asText());
        assertEquals("best guess, not confirmed", j.get("bestGuess").get("label").asText());
        assertEquals("Punjab", j.get("bestGuess").get("provinces").get(0).get("place").asText());
        assertEquals("Lahore", j.get("bestGuess").get("districts").get(0).get("place").asText());
        assertTrue(j.get("path").isEmpty());
    }

    private static Clue match(String name, String place, double strength) {
        return new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH, name, Optional.of(place), Optional.of(Level.CITY),
                strength, OptionalDouble.empty(), Optional.of(name));
    }

    /** The mapMatch the page gets for a result with these extra clues; every match but "Lost" is on the map. */
    private JsonNode mapMatch(PhotoResult r, Clue... clues) throws Exception {
        server = DemoServer.start(photo -> new PhotoResult(photo.id(), r.verdict(), List.of(), List.of(), List.of(clues),
                r.bestGuess(), Set.of()), tree(), 0, 1_000, Examples.none(), c -> c.value().equals("Lost")
                ? Optional.empty() : Optional.of(new Feature(c.value(), Optional.empty(), Optional.empty(), "shop=mall",
                        31.5, 74.3, Optional.empty(), "Lahore", Optional.empty())));
        return JSON.readTree(post("/api/locate", new byte[] {(byte) 0xff, (byte) 0xd8, 1}).body()).get("mapMatch");
    }

    @Test
    void mapMatchSaysWhatWasFoundAndWhere() throws Exception {
        JsonNode m = mapMatch(unknownWithGuess("p"), match("Weaker", "Karachi", 0.6), match("Mall", "Lahore", 0.9));
        assertEquals("Mall", m.get("name").asText());
        assertEquals(31.5, m.get("lat").asDouble(), 1e-9);
        assertEquals(74.3, m.get("lon").asDouble(), 1e-9);
    }

    @Test
    void mapMatchAtTheVotingStrengthIsShown() throws Exception {
        assertEquals("Mall", mapMatch(unknownWithGuess("p"), match("Mall", "Lahore", 0.5)).get("name").asText());
    }

    @Test
    void mapMatchTooWeakToVoteIsNotShown() throws Exception {
        assertNull(mapMatch(unknownWithGuess("p"), match("Mall", "Lahore", 0.49)));
    }

    @Test
    void mapMatchWithNoKnownSpotGivesWayToTheNext() throws Exception {
        assertEquals("Mall", mapMatch(unknownWithGuess("p"), match("Lost", "Lahore", 0.9),
                match("Mall", "Lahore", 0.8)).get("name").asText());
    }

    @Test
    void mapMatchOutsideTheAnswerIsNotShown() throws Exception {
        assertEquals("Mall", mapMatch(lahore("p"), match("Elsewhere", "Karachi", 0.9), match("Mall", "Lahore", 0.8))
                .get("name").asText());
    }

    @Test
    void lockedAnswerHasNoBestGuess() throws Exception {
        start(photo -> lahore(photo.id()));
        JsonNode j = JSON.readTree(post("/api/locate", new byte[] {(byte) 0xff, (byte) 0xd8, 1}).body());
        assertFalse(j.has("bestGuess"));
    }

    private DemoServer start(DemoServer.Locator locator) throws IOException {
        server = DemoServer.start(locator, tree(), 0, 1_000);
        return server;
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    private HttpResponse<String> post(String path, byte[] body) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(server.uri().resolve(path)).header("Content-Type", "image/jpeg")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<byte[]> get(String path) throws IOException, InterruptedException {
        return http.send(HttpRequest.newBuilder(server.uri().resolve(path)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    @Test
    void withoutExamplesTheListIsEmpty() throws Exception {
        start(photo -> lahore(photo.id()));
        assertTrue(JSON.readTree(get("/api/examples").body()).get("examples").isEmpty());
        assertEquals(404, get("/examples/a.jpg").statusCode());
    }

    @Test
    void examplesAreListedWithTheirLabelAndServedUnchanged(@TempDir Path dir) throws Exception {
        byte[] photo = {(byte) 0xff, (byte) 0xd8, 1, 2};
        Files.write(dir.resolve("a.jpg"), photo);
        Files.write(dir.resolve("other.jpg"), photo);
        Files.writeString(dir.resolve(Examples.LIST_FILE),
                "[{\"file\":\"a.jpg\",\"title\":\"T\",\"shows\":\"S\",\"truth\":\"Lahore\"}]");
        server = DemoServer.start(p -> lahore(p.id()), tree(), 0, 1_000, Examples.load(dir));
        JsonNode j = JSON.readTree(get("/api/examples").body());
        assertEquals("examples, not results", j.get("label").asText());
        JsonNode first = j.get("examples").get(0);
        assertEquals("a.jpg", first.get("file").asText());
        assertEquals("T", first.get("title").asText());
        assertEquals("S", first.get("shows").asText());
        assertEquals("Lahore", first.get("truth").asText());
        HttpResponse<byte[]> r = get("/examples/a.jpg");
        assertEquals("image/jpeg", r.headers().firstValue("Content-Type").orElse(""));
        org.junit.jupiter.api.Assertions.assertArrayEquals(photo, r.body());
        assertEquals(404, get("/examples/other.jpg").statusCode());
        assertEquals(404, get("/examples/" + Examples.LIST_FILE).statusCode());
    }

    @Test
    void pageIsServed() throws Exception {
        start(photo -> lahore(photo.id()));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(server.uri()).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
        assertTrue(r.body().contains("Clueless"));
        assertTrue(r.body().contains(", not confirmed"), "the page must call a best guess not confirmed");
    }

    @Test
    void locateReturnsTheVerdictWithCoordinatesAndTheReport() throws Exception {
        start(photo -> {
            seen.add(photo.file());
            assertTrue(Files.exists(photo.file()));
            return lahore(photo.id());
        });
        HttpResponse<String> r = post("/api/locate", new byte[] {(byte) 0xff, (byte) 0xd8, 1});
        assertEquals(200, r.statusCode(), r.body());
        JsonNode j = JSON.readTree(r.body());
        assertEquals("LOCKED", j.get("status").asText());
        assertEquals("Lahore, Punjab (city), agreed by TEXT and MAP", j.get("headline").asText());
        JsonNode city = j.get("path").get(1);
        assertEquals("Lahore", city.get("place").asText());
        assertEquals(31.52, city.get("lat").asDouble(), 1e-9);
        assertEquals(74.36, city.get("lon").asDouble(), 1e-9);
        assertEquals("Gourmet Bakers", j.get("clues").get(0).get("value").asText());
        assertTrue(j.get("report").size() > 3);
        assertFalse(Files.exists(seen.get(0)), "uploaded file was not deleted");
    }

    @Test
    void emptyUploadIsABadRequest() throws Exception {
        start(photo -> lahore(photo.id()));
        assertEquals(400, post("/api/locate", new byte[0]).statusCode());
    }

    @Test
    void tooBigUploadIsRefused() throws Exception {
        start(photo -> lahore(photo.id()));
        assertEquals(413, post("/api/locate", new byte[2_000]).statusCode());
    }

    @Test
    void getOnLocateIsNotAllowed() throws Exception {
        start(photo -> lahore(photo.id()));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(server.uri().resolve("/api/locate")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(405, r.statusCode());
    }

    @Test
    void locatorFailureIsAServerErrorWithAMessage() throws Exception {
        start(photo -> {
            throw new IllegalStateException("boom");
        });
        HttpResponse<String> r = post("/api/locate", new byte[] {1, 2});
        assertEquals(500, r.statusCode());
        assertTrue(JSON.readTree(r.body()).get("error").asText().contains("boom"));
    }

    @Test
    void unknownPathIsNotFound() throws Exception {
        start(photo -> lahore(photo.id()));
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(server.uri().resolve("/nope")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(404, r.statusCode());
    }

    @Test
    void uriUsesTheChosenPort() throws Exception {
        start(photo -> lahore(photo.id()));
        URI u = server.uri();
        assertEquals("127.0.0.1", u.getHost());
        assertTrue(u.getPort() > 0);
    }
}
