package pk.clueless.agents;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;

import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.ml.ModelServerClient;
import pk.clueless.testsupport.FakeModelServer;
import pk.clueless.testsupport.FakeModelServer.Reply;
import pk.clueless.testsupport.SmallTree;

/**
 * Tests for LooksLikeAgent. The fake server scores each label it is sent from a table.
 *
 * Partitions: labels taken from the rules and provinces | scene threshold at 0.3 | province
 * threshold at 0.4 | only the best province | no scene rules
 */
class LooksLikeAgentTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<Rule> RULES = RuleFileParser.parse("""
            when scene shows "canal" then boost province Punjab by 0.5
            when scene shows "Orange Line train" then boost city Lahore by 0.95
            when scene is private_house then refuse
            when sign shows "LESCO" then boost city Lahore by 0.9
            """).rules();

    @TempDir
    Path dir;

    private FakeModelServer server;
    private Photo photo;
    private final Map<String, Double> scores = new HashMap<>();
    private final List<List<String>> labelsSent = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        server = new FakeModelServer().on("/looks-like", body -> {
            try {
                JsonNode req = JSON.readTree(body);
                List<String> labels = new ArrayList<>();
                ArrayNode out = JSON.createArrayNode();
                for (JsonNode l : req.get("labels")) {
                    labels.add(l.asText());
                    out.addObject().put("label", l.asText()).put("score", scores.getOrDefault(l.asText(), 0.0));
                }
                labelsSent.add(labels);
                return Reply.ok(out.toString());
            } catch (IOException e) {
                return new Reply(400, "{}", 0);
            }
        });
        Path file = dir.resolve("p.bin");
        Files.write(file, new byte[] {3});
        photo = new Photo("p001", file);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    /** An agent as made by default: the province guess is off. */
    private LooksLikeAgent agent(List<Rule> rules) {
        return new LooksLikeAgent(new ModelServerClient(server.uri(), Duration.ofSeconds(5)), rules, new SmallTree());
    }

    /** An agent with the province guess turned on. */
    private LooksLikeAgent guessing(List<Rule> rules) {
        return new LooksLikeAgent(new ModelServerClient(server.uri(), Duration.ofSeconds(5)), rules, new SmallTree(),
                true);
    }

    private static Clue scene(ClueKind kind, String value, double strength) {
        return new Clue(EvidenceType.LOOK, kind, value, Optional.empty(), Optional.empty(), strength,
                OptionalDouble.empty());
    }

    @Nested
    class Labels {
        @Test
        void sceneLabelsComeFromTheRulesAndProvinceLabelsFromTheTree() throws Exception {
            guessing(RULES).read(photo);
            assertEquals(2, labelsSent.size());
            List<String> sceneCall = labelsSent.get(0);
            assertTrue(sceneCall.containsAll(List.of(LooksLikeAgent.sceneLabel("canal"),
                    LooksLikeAgent.sceneLabel("Orange Line train"), LooksLikeAgent.sceneLabel("private_house"))),
                    sceneCall.toString());
            assertTrue(sceneCall.containsAll(LooksLikeAgent.NEUTRAL_LABELS), sceneCall.toString());
            assertEquals(List.of("a street in Punjab, Pakistan", "a street in Sindh, Pakistan",
                    "a street in Islamabad Capital Territory, Pakistan"), labelsSent.get(1));
        }

        @Test
        void sceneLabelIsReadableText() {
            assertEquals("a photo of private house", LooksLikeAgent.sceneLabel("private_house"));
        }

        @Test
        void noSceneRulesMeansOnlyTheProvinceCall() throws Exception {
            guessing(RuleFileParser.parse("when sign shows \"LESCO\" then boost city Lahore by 0.9").rules()).read(photo);
            assertEquals(1, labelsSent.size());
        }
    }

    @Nested
    class SceneThreshold {
        @Test
        void exactlyPointThreeCountsAndJustBelowDoesNot() throws Exception {
            scores.put(LooksLikeAgent.sceneLabel("canal"), 0.3);
            scores.put(LooksLikeAgent.sceneLabel("private_house"), 0.2999);
            assertEquals(List.of(scene(ClueKind.SCENE_TAG, "canal", 0.3)), agent(RULES).read(photo));
        }

        @Test
        void sceneIsBecomesSceneKind() throws Exception {
            scores.put(LooksLikeAgent.sceneLabel("private_house"), 0.85);
            assertEquals(List.of(scene(ClueKind.SCENE_KIND, "private_house", 0.85)), agent(RULES).read(photo));
        }

        @Test
        void neutralLabelsNeverBecomeClues() throws Exception {
            LooksLikeAgent.NEUTRAL_LABELS.forEach(l -> scores.put(l, 0.9));
            assertEquals(List.of(), agent(RULES).read(photo));
        }
    }

    /** When the server has a trained province classifier, it replaces the zero-shot province labels. */
    @Nested
    class TrainedClassifier {
        private void classifier(String json) {
            server.on("/province-scores", Reply.ok(json));
        }

        private boolean provinceLabelsSent() {
            return labelsSent.stream().flatMap(List::stream).anyMatch(l -> l.startsWith("a street in"));
        }

        private List<Clue> guesses(List<Clue> clues) {
            return clues.stream().filter(c -> c.kind() == ClueKind.PLACE_GUESS).toList();
        }

        @Test
        void sureEnoughGivesTheGuessAndNoLabelsAreSent() throws Exception {
            classifier("[{\"label\":\"Sindh\",\"score\":0.8},{\"label\":\"Punjab\",\"score\":0.2}]");
            List<Clue> g = guesses(guessing(RULES).read(photo));
            assertEquals(1, g.size());
            assertEquals(Optional.of("Sindh"), g.get(0).place());
            assertEquals(Optional.of(Level.PROVINCE), g.get(0).level());
            assertEquals(0.8, g.get(0).strength(), 1e-12);
            assertTrue(g.get(0).value().contains("Sindh"), g.get(0).value());
            assertTrue(!provinceLabelsSent());
        }

        @Test
        void exactlyTheMinimumCountsAndJustBelowDoesNot() throws Exception {
            classifier("[{\"label\":\"Sindh\",\"score\":0.7},{\"label\":\"Punjab\",\"score\":0.3}]");
            assertEquals(1, guesses(guessing(RULES).read(photo)).size());
            classifier("[{\"label\":\"Sindh\",\"score\":0.69},{\"label\":\"Punjab\",\"score\":0.31}]");
            assertEquals(List.of(), guesses(guessing(RULES).read(photo)));
            assertTrue(!provinceLabelsSent());   // not sure is an answer too: no fallback
        }

        @Test
        void aProvinceTheTreeDoesNotKnowIsIgnored() throws Exception {
            classifier("[{\"label\":\"Atlantis\",\"score\":0.9},{\"label\":\"Sindh\",\"score\":0.1}]");
            assertEquals(List.of(), guesses(guessing(RULES).read(photo)));
        }

        @Test
        void noClassifierOnTheServerFallsBackToTheLabels() throws Exception {
            server.on("/province-scores", new Reply(503, "{\"detail\":\"no province classifier\"}", 0));
            guessing(RULES).read(photo);
            assertTrue(provinceLabelsSent());
        }

        @Test
        void anotherClassifierFailureIsAnAgentFailure() {
            server.on("/province-scores", new Reply(500, "{\"detail\":\"boom\"}", 0));
            assertThrows(pk.clueless.ml.ModelServerException.class, () -> guessing(RULES).read(photo));
        }

        @Test
        void minimumConstant() {
            assertEquals(0.7, LooksLikeAgent.CLASSIFIER_MIN_SCORE);
        }
    }

    @Nested
    class ProvinceThreshold {
        @Test
        void exactlyPointFourCounts() throws Exception {
            scores.put("a street in Sindh, Pakistan", 0.4);
            assertEquals(List.of(new Clue(EvidenceType.LOOK, ClueKind.PLACE_GUESS, "a street in Sindh, Pakistan",
                    Optional.of("Sindh"), Optional.of(Level.PROVINCE), 0.4, OptionalDouble.empty())),
                    guessing(RULES).read(photo));
        }

        @Test
        void justBelowPointFourDoesNotCount() throws Exception {
            scores.put("a street in Sindh, Pakistan", 0.3999);
            assertEquals(List.of(), guessing(RULES).read(photo));
        }

        @Test
        void onlyTheBestProvinceIsUsed() throws Exception {
            scores.put("a street in Punjab, Pakistan", 0.45);
            scores.put("a street in Sindh, Pakistan", 0.41);
            List<Clue> clues = guessing(RULES).read(photo);
            assertEquals(1, clues.size());
            assertEquals(Optional.of("Punjab"), clues.get(0).place());
        }

        @Test
        void thresholdsAreTheDocumentedConstants() {
            assertEquals(0.3, LooksLikeAgent.SCENE_MIN_SCORE);
            assertEquals(0.4, LooksLikeAgent.PROVINCE_MIN_SCORE);
        }
    }

    /** The province guess is off unless asked for: on unseen uploaders it was mostly wrong. */
    @Nested
    class ProvinceGuessOffByDefault {
        private final java.util.concurrent.atomic.AtomicBoolean classifierAsked =
                new java.util.concurrent.atomic.AtomicBoolean();

        @BeforeEach
        void sureClassifierAndSureLabels() {
            server.on("/province-scores", body -> {
                classifierAsked.set(true);
                return Reply.ok("[{\"label\":\"Sindh\",\"score\":0.95},{\"label\":\"Punjab\",\"score\":0.05}]");
            });
            scores.put("a street in Sindh, Pakistan", 0.9);
        }

        @Test
        void noProvinceCallAndNoProvinceClue() throws Exception {
            List<Clue> clues = agent(RULES).read(photo);
            assertTrue(clues.stream().noneMatch(c -> c.kind() == ClueKind.PLACE_GUESS), clues.toString());
            assertFalse(classifierAsked.get());
            assertEquals(1, labelsSent.size());
            assertTrue(labelsSent.get(0).stream().noneMatch(l -> l.startsWith("a street in")));
        }

        @Test
        void sceneCluesStillCome() throws Exception {
            scores.put(LooksLikeAgent.sceneLabel("canal"), 0.5);
            assertEquals(List.of(scene(ClueKind.SCENE_TAG, "canal", 0.5)), agent(RULES).read(photo));
        }

        @Test
        void noSceneRulesMeansNoCallAtAll() throws Exception {
            agent(RuleFileParser.parse("when sign shows \"LESCO\" then boost city Lahore by 0.9").rules()).read(photo);
            assertEquals(List.of(), labelsSent);
            assertFalse(classifierAsked.get());
        }

        @Test
        void falseIsTheSameAsTheDefault() throws Exception {
            LooksLikeAgent off = new LooksLikeAgent(new ModelServerClient(server.uri(), Duration.ofSeconds(5)), RULES,
                    new SmallTree(), false);
            assertTrue(off.read(photo).stream().noneMatch(c -> c.kind() == ClueKind.PLACE_GUESS));
            assertFalse(classifierAsked.get());
        }

        @Test
        void turnedOnItGuessesAgain() throws Exception {
            assertTrue(guessing(RULES).read(photo).stream().anyMatch(c -> c.kind() == ClueKind.PLACE_GUESS));
            assertTrue(classifierAsked.get());
        }
    }

    @Nested
    class Basics {
        @Test
        void agentIsLook() {
            assertEquals(EvidenceType.LOOK, agent(RULES).type());
        }

        @Test
        void nullsAreRejected() {
            ModelServerClient c = new ModelServerClient(server.uri(), Duration.ofSeconds(1));
            assertThrows(NullPointerException.class, () -> new LooksLikeAgent(null, RULES, new SmallTree()));
            assertThrows(NullPointerException.class, () -> new LooksLikeAgent(c, null, new SmallTree()));
            assertThrows(NullPointerException.class, () -> new LooksLikeAgent(c, RULES, null));
        }
    }
}
