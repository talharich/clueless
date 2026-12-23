package pk.clueless.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static pk.clueless.testsupport.Clues.at;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import pk.clueless.agents.Agent;
import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Level;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;
import pk.clueless.dto.ClueKind;
import pk.clueless.engine.CandidateChecker;
import pk.clueless.engine.FeatureIndex;
import pk.clueless.engine.NationwideLookup;
import pk.clueless.engine.OsmCandidateChecker;
import pk.clueless.engine.RuleEngine;
import pk.clueless.engine.ZoomSearch;
import pk.clueless.geo.FilePlaceTree;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.ScoredGuessMap;
import pk.clueless.geo.ScoredPlace;
import pk.clueless.safety.GateResult;
import pk.clueless.safety.PrivacyGate;
import pk.clueless.testsupport.Clues;
import pk.clueless.testsupport.SmallTree;
import pk.clueless.verdict.Verdict;
import pk.clueless.verdict.Voter;

/**
 * Tests for the photo pipeline, with the real engine, map, search and voter, and fake agents.
 *
 * Partitions: no photos | one photo | many photos and workers | slow agent | failing agent
 * | refused photo among others | threads cleaned up | bad arguments
 */
class PhotoPipelineTest {

    private static final List<Rule> RULES = RuleFileParser.parse("when scene is private_house then refuse").rules();
    private static final CandidateChecker NO_CLUES = (place, level, photoClues) -> List.of();

    private final SmallTree tree = new SmallTree();
    private final Supplier<GuessMap> maps = () -> new ScoredGuessMap(tree);
    private final RuleEngine engine = new RuleEngine();

    /** Returns canned clues per photo id; can sleep per photo id or throw for some ids. */
    private static final class FakeAgent implements Agent {
        private final EvidenceType type;
        private final Map<String, List<Clue>> clues;
        private final Map<String, Long> sleepMs;
        private final Set<String> throwFor;

        FakeAgent(EvidenceType type, Map<String, List<Clue>> clues, Map<String, Long> sleepMs, Set<String> throwFor) {
            this.type = type;
            this.clues = clues;
            this.sleepMs = sleepMs;
            this.throwFor = throwFor;
        }

        @Override
        public EvidenceType type() {
            return type;
        }

        @Override
        public List<Clue> read(Photo photo) throws Exception {
            Thread.sleep(sleepMs.getOrDefault(photo.id(), 0L));
            if (throwFor.contains(photo.id())) {
                throw new IllegalStateException("model server is down");
            }
            return clues.getOrDefault(photo.id(), List.of());
        }
    }

    private static List<Photo> photos(int n) {
        return IntStream.range(0, n).mapToObj(i -> new Photo(String.format("p%03d", i), Path.of("p" + i + ".jpg")))
                .toList();
    }

    /** Even photos point to Lahore, odd photos to Karachi, from this evidence type. */
    private static Map<String, List<Clue>> canned(EvidenceType type, List<Photo> photos) {
        Map<String, List<Clue>> m = new HashMap<>();
        for (int i = 0; i < photos.size(); i++) {
            String city = i % 2 == 0 ? "Lahore" : "Karachi";
            m.put(photos.get(i).id(), List.of(at(type, city, Level.CITY, 0.9)));
        }
        return m;
    }

    private static FakeAgent agent(EvidenceType type, List<Photo> photos) {
        return new FakeAgent(type, canned(type, photos), Map.of(), Set.of());
    }

    /** The existing tests are about everything after the gate, so they let every photo through. */
    private static final PrivacyGate ALLOW_ALL = photo -> GateResult.allow();

    private PhotoPipeline pipeline(List<Agent> agents, int workers, Duration timeout) {
        return pipeline(ALLOW_ALL, agents, workers, timeout);
    }

    private PhotoPipeline pipeline(PrivacyGate gate, List<Agent> agents, int workers, Duration timeout) {
        ZoomSearch search = new ZoomSearch(engine, tree, maps);
        return new PhotoPipeline(gate, agents, RULES, search, new Voter(engine, tree), NO_CLUES, maps, workers, timeout);
    }

    /** Wraps an agent and records which photo ids it was asked about. */
    private static final class Counting implements Agent {
        private final Agent inner;
        private final List<String> seen = new java.util.concurrent.CopyOnWriteArrayList<>();

        Counting(Agent inner) {
            this.inner = inner;
        }

        @Override
        public EvidenceType type() {
            return inner.type();
        }

        @Override
        public List<Clue> read(Photo photo) throws Exception {
            seen.add(photo.id());
            return inner.read(photo);
        }
    }

    @Nested
    class PrivacyGateFirst {
        @Test
        @Timeout(10)
        void blockedPhotoIsRefusedAndNoAgentSeesIt() {
            List<Photo> three = photos(3);
            List<Counting> agents = List.of(new Counting(agent(EvidenceType.TEXT, three)),
                    new Counting(agent(EvidenceType.LOOK, three)), new Counting(agent(EvidenceType.MAP, three)));
            PrivacyGate gate = photo -> photo.id().equals("p001")
                    ? new GateResult(false, "looks like a private home") : GateResult.allow();

            List<PhotoResult> results = pipeline(gate, List.copyOf(agents), 2, Duration.ofSeconds(5)).run(three);

            PhotoResult blocked = results.get(1);
            assertEquals(Verdict.Status.REFUSED, blocked.verdict().status());
            assertTrue(blocked.verdict().explanation().stream().anyMatch(l -> l.contains("looks like a private home")),
                    blocked.verdict().explanation().toString());
            assertEquals(List.of(), blocked.firedRules());
            assertEquals(Optional.empty(), blocked.bestGuess());
            for (Counting a : agents) {
                assertFalse(a.seen.contains("p001"), a.type() + " saw the blocked photo");
                assertEquals(Set.of("p000", "p002"), Set.copyOf(a.seen));
            }
            assertEquals(Verdict.Status.LOCKED, results.get(0).verdict().status());
            assertEquals(Verdict.Status.LOCKED, results.get(2).verdict().status());
        }

        @Test
        @Timeout(10)
        void gateThatThrowsBlocksThePhoto() {
            List<Photo> one = photos(1);
            Counting text = new Counting(agent(EvidenceType.TEXT, one));
            PrivacyGate broken = photo -> {
                throw new IllegalStateException("gate crashed");
            };
            PhotoResult r = pipeline(broken, List.of(text), 1, Duration.ofSeconds(5)).run(one).get(0);
            assertEquals(Verdict.Status.REFUSED, r.verdict().status());
            assertEquals(List.of(), text.seen);
        }

        @Test
        void nullGateIsRejected() {
            assertThrows(NullPointerException.class, () -> pipeline(null, List.of(), 1, Duration.ofSeconds(1)));
        }
    }

    private static Set<String> livePipelineThreads() {
        Set<String> names = new HashSet<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && t.getName().startsWith(PhotoPipeline.THREAD_PREFIX)) {
                names.add(t.getName());
            }
        }
        return names;
    }

    @AfterEach
    @Timeout(5)
    void noPipelineThreadIsLeftRunning() throws InterruptedException {
        // a thread can still be finishing its last line just after awaitTermination; give it a moment
        for (int i = 0; i < 100 && !livePipelineThreads().isEmpty(); i++) {
            Thread.sleep(10);
        }
        assertEquals(Set.of(), livePipelineThreads());
    }

    @Nested
    class Sizes {
        @Test
        @Timeout(10)
        void noPhotosGivesNoResults() {
            assertEquals(List.of(), pipeline(List.of(), 2, Duration.ofSeconds(5)).run(List.of()));
        }

        @Test
        @Timeout(10)
        void onePhotoIsLockedWhenThreeAgentsAgree() {
            List<Photo> one = photos(1);
            PhotoResult r = pipeline(List.of(agent(EvidenceType.TEXT, one), agent(EvidenceType.LOOK, one),
                    agent(EvidenceType.MAP, one)), 2, Duration.ofSeconds(5)).run(one).get(0);
            assertEquals("p000", r.photoId());
            assertEquals(Verdict.Status.LOCKED, r.verdict().status());
            assertEquals("Lahore", r.verdict().lockedPath().get(1).place());
            assertEquals(List.of(), r.warnings());
            assertEquals("Lahore", r.bestGuess().orElseThrow().districts().get(0).place());
        }

        @Test
        @Timeout(60)
        void fiftyPhotosOnFourWorkersMatchOneWorker() {
            List<Photo> fifty = photos(50);
            Random random = new Random(42);
            List<Agent> agents = List.of(EvidenceType.values()).stream().<Agent>map(type -> {
                Map<String, Long> sleeps = new HashMap<>();
                fifty.forEach(p -> sleeps.put(p.id(), (long) random.nextInt(8)));
                return new FakeAgent(type, canned(type, fifty), sleeps, Set.of());
            }).toList();

            List<PhotoResult> parallel = pipeline(agents, 4, Duration.ofSeconds(5)).run(fifty);
            List<PhotoResult> serial = pipeline(agents, 1, Duration.ofSeconds(5)).run(fifty);

            assertEquals(50, parallel.size());
            assertEquals(fifty.stream().map(Photo::id).toList(), parallel.stream().map(PhotoResult::photoId).toList());
            assertEquals(serial, parallel);
            assertEquals("Karachi", parallel.get(1).verdict().lockedPath().get(1).place());
        }
    }

    @Nested
    class AgentProblems {
        @Test
        @Timeout(10)
        void slowAgentTimesOutAndTheOtherTwoStillLock() {
            List<Photo> one = photos(1);
            FakeAgent slow = new FakeAgent(EvidenceType.LOOK, canned(EvidenceType.LOOK, one),
                    Map.of("p000", 5_000L), Set.of());
            PhotoResult r = pipeline(List.of(agent(EvidenceType.TEXT, one), slow, agent(EvidenceType.MAP, one)), 1,
                    Duration.ofMillis(200)).run(one).get(0);
            assertEquals(Verdict.Status.LOCKED, r.verdict().status());
            assertEquals(Set.of(EvidenceType.TEXT, EvidenceType.MAP), r.verdict().agreeing());
            assertTrue(r.warnings().stream().anyMatch(w -> w.contains("LOOK") && w.contains("timed out")),
                    r.warnings().toString());
        }

        @Test
        @Timeout(10)
        void failingAgentAddsAWarning() {
            List<Photo> one = photos(1);
            FakeAgent broken = new FakeAgent(EvidenceType.MAP, Map.of(), Map.of(), Set.of("p000"));
            PhotoResult r = pipeline(List.of(agent(EvidenceType.TEXT, one), agent(EvidenceType.LOOK, one), broken), 1,
                    Duration.ofSeconds(5)).run(one).get(0);
            assertEquals(Verdict.Status.LOCKED, r.verdict().status());
            assertTrue(r.warnings().stream().anyMatch(w -> w.contains("MAP") && w.contains("model server is down")),
                    r.warnings().toString());
        }

        @Test
        @Timeout(10)
        void refusedPhotoDoesNotStopTheOthers() {
            List<Photo> three = photos(3);
            Map<String, List<Clue>> look = new HashMap<>(canned(EvidenceType.LOOK, three));
            look.put("p001", List.of(Clues.privateHouse()));
            List<Agent> agents = List.of(agent(EvidenceType.TEXT, three),
                    new FakeAgent(EvidenceType.LOOK, look, Map.of(), Set.of()), agent(EvidenceType.MAP, three));
            List<PhotoResult> results = pipeline(agents, 2, Duration.ofSeconds(5)).run(three);
            assertEquals(List.of(Verdict.Status.LOCKED, Verdict.Status.REFUSED, Verdict.Status.LOCKED),
                    results.stream().map(r -> r.verdict().status()).toList());
            assertTrue(results.get(1).firedRules().get(0).contains("refuse"));
        }
    }

    @Nested
    class MapLookup {
        private final FilePlaceTree places = FilePlaceTree.load(resource("small-places.json"));
        private final Supplier<GuessMap> placeMaps = () -> new ScoredGuessMap(places);
        private final FeatureIndex features = FeatureIndex.load(resource("small-features.jsonl"), places);
        private final Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

        private Path resource(String name) {
            try {
                return Path.of(PhotoPipelineTest.class.getResource("/places/" + name).toURI());
            } catch (java.net.URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }

        private PhotoResult runWithSign(String signText) {
            List<Photo> one = photos(1);
            Clue sign = new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, signText, Optional.empty(), Optional.empty(),
                    0.6, OptionalDouble.empty());
            Clue textGuess = at(EvidenceType.TEXT, "Lahore", Level.CITY, 0.6);
            Agent text = new FakeAgent(EvidenceType.TEXT, Map.of("p000", List.of(sign, textGuess)), Map.of(), Set.of());
            ZoomSearch search = new ZoomSearch(engine, places, placeMaps);
            Voter voter = new Voter(engine, places);
            OsmCandidateChecker checker = new OsmCandidateChecker(features, clock);
            return new PhotoPipeline(ALLOW_ALL, List.of(text), RULES, search, voter, checker,
                    new NationwideLookup(features, clock), placeMaps, 1, Duration.ofSeconds(5)).run(one).get(0);
        }

        private static List<String> placesOf(List<ScoredPlace> path) {
            return path.stream().map(ScoredPlace::place).toList();
        }

        @Test
        @Timeout(10)
        void signMatchingAShopInLahoreEndsWithMapVotingForLahore() {
            PhotoResult r = runWithSign("GOURMET BAKERS");
            List<String> map = placesOf(r.verdict().votes().get(EvidenceType.MAP));
            assertEquals(List.of("Punjab", "Lahore", "Gulberg"), map);
            assertEquals(Verdict.Status.LOCKED, r.verdict().status());
            assertEquals("Lahore", r.verdict().lockedPath().get(1).place());
            assertEquals(Set.of(EvidenceType.TEXT, EvidenceType.MAP), r.verdict().agreeing());
        }

        @Test
        @Timeout(10)
        void resultCarriesEveryClueIncludingTheMapMatch() {
            PhotoResult r = runWithSign("GOURMET BAKERS");
            assertTrue(r.clues().stream().anyMatch(c -> c.kind() == ClueKind.SIGN_TEXT));
            assertTrue(r.clues().stream().anyMatch(c -> c.kind() == ClueKind.MAP_MATCH
                    && c.place().equals(Optional.of("Gulberg"))));
        }

        @Test
        @Timeout(10)
        void resultKeepsTheTextsThatFiredRulesAndTheReportHidesTheRest() {
            List<Photo> one = photos(1);
            List<Clue> signs = List.of(
                    new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "Gourmet Bakers", Optional.empty(), Optional.empty(),
                            0.9, OptionalDouble.empty(), Optional.of("Gourmet Bakers")),
                    new Clue(EvidenceType.TEXT, ClueKind.SIGN_TEXT, "Malik Shakeel Ahmed", Optional.empty(),
                            Optional.empty(), 0.9, OptionalDouble.empty(), Optional.of("Malik Shakeel Ahmed")));
            Agent text = new FakeAgent(EvidenceType.TEXT, Map.of("p000", signs), Map.of(), Set.of());
            List<Rule> rules = RuleFileParser.parse("when sign shows \"Gourmet\" then boost city Lahore by 0.6").rules();
            PhotoResult r = new PhotoPipeline(ALLOW_ALL, List.of(text), rules, new ZoomSearch(engine, places, placeMaps),
                    new Voter(engine, places), (place, level, photoClues) -> List.of(), placeMaps, 1,
                    Duration.ofSeconds(5)).run(one).get(0);
            assertEquals(Set.of("Gourmet Bakers"), r.ruleTexts());
            assertFalse(pk.clueless.verdict.EvidenceReport.of(r).lines().stream().anyMatch(l -> l.contains("Malik")));
        }

        @Test
        @Timeout(10)
        void unknownSignGivesNoMapVote() {
            PhotoResult r = runWithSign("Nowhere Mart");
            assertEquals(List.of(), r.verdict().votes().get(EvidenceType.MAP));
        }

        @Test
        void nullLookupIsRejected() {
            ZoomSearch search = new ZoomSearch(engine, places, placeMaps);
            assertThrows(NullPointerException.class, () -> new PhotoPipeline(ALLOW_ALL, List.of(), RULES, search,
                    new Voter(engine, places), NO_CLUES, null, placeMaps, 1, Duration.ofSeconds(1)));
        }
    }

    @Nested
    class Setup {
        @Test
        void defaultsAreTheDocumentedConstants() {
            assertEquals(Duration.ofSeconds(20), PhotoPipeline.DEFAULT_AGENT_TIMEOUT);
            assertEquals(2, PhotoPipeline.DEFAULT_WORKERS);
        }

        @Test
        void badArgumentsAreRejected() {
            assertThrows(IllegalArgumentException.class, () -> pipeline(List.of(), 0, Duration.ofSeconds(1)));
            assertThrows(IllegalArgumentException.class, () -> pipeline(List.of(), 1, Duration.ZERO));
            assertThrows(NullPointerException.class, () -> pipeline(null, 1, Duration.ofSeconds(1)));
            assertThrows(NullPointerException.class, () -> pipeline(List.of(), 1, Duration.ofSeconds(1)).run(null));
        }

        @Test
        @Timeout(10)
        void inputListIsNotModifiedAndDuplicateIdsAreRejected() {
            List<Photo> one = photos(1);
            List<Photo> twice = List.of(one.get(0), one.get(0));
            assertThrows(IllegalArgumentException.class,
                    () -> pipeline(List.of(), 1, Duration.ofSeconds(1)).run(twice));
            assertFalse(pipeline(List.of(), 1, Duration.ofSeconds(1)).run(one).isEmpty());
        }
    }
}
