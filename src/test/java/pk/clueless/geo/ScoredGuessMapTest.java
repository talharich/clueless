package pk.clueless.geo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import pk.clueless.dsl.ast.Level;

/**
 * Tests for ScoredGuessMap, grouped by input partition.
 *
 * Partitions:
 *   fresh map | boost (one level, city raising its province, many boosts) | restrict (one level,
 *   deeper level ruling out other provinces, then boost, every brother ruled out)
 *   | bad arguments (route, unknown place, wrong level, strength at and outside (0, 1),
 *   empty restrict, nulls, repeated names) | score of unknown or mismatched places
 *   | topPath | childShares | order of updates | many threads at once
 */
class ScoredGuessMapTest {

    private static final double EPS = 1e-9;

    /** Every scored place in the standard tree, with its level. */
    private static final Map<String, Level> ALL = new LinkedHashMap<>();

    static {
        for (String p : List.of("Punjab", "Sindh", "Islamabad Capital Territory")) {
            ALL.put(p, Level.PROVINCE);
        }
        for (String p : List.of("Lahore", "Rawalpindi", "Karachi", "Islamabad")) {
            ALL.put(p, Level.CITY);
        }
        for (String p : List.of("Gulberg", "DHA", "Clifton")) {
            ALL.put(p, Level.AREA);
        }
    }

    private ScoredGuessMap map;

    @BeforeEach
    void setUp() {
        map = new ScoredGuessMap(TestPlaceTree.standard());
    }

    private static Map<String, Double> allShares(GuessMap m) {
        Map<String, Double> out = new LinkedHashMap<>();
        ALL.forEach((place, level) -> out.put(place, m.score(level, place)));
        return out;
    }

    private static void assertSameShares(GuessMap expected, GuessMap actual) {
        Map<String, Double> e = allShares(expected);
        Map<String, Double> a = allShares(actual);
        for (String place : ALL.keySet()) {
            assertEquals(e.get(place), a.get(place), EPS, place);
        }
    }

    @Nested
    class FreshMap {
        @Test
        void everyGroupOfBrothersStartsEqual() {
            assertEquals(1.0 / 3, map.score(Level.PROVINCE, "Punjab"), EPS);
            assertEquals(1.0 / 3, map.score(Level.PROVINCE, "Sindh"), EPS);
            assertEquals(1.0 / 3, map.score(Level.PROVINCE, "Islamabad Capital Territory"), EPS);
            assertEquals(0.5, map.score(Level.CITY, "Lahore"), EPS);
            assertEquals(0.5, map.score(Level.CITY, "Rawalpindi"), EPS);
            assertEquals(1.0, map.score(Level.CITY, "Karachi"), EPS);
            assertEquals(0.5, map.score(Level.AREA, "Gulberg"), EPS);
            assertEquals(0.5, map.score(Level.AREA, "DHA"), EPS);
            assertEquals(1.0, map.score(Level.AREA, "Clifton"), EPS);
        }
    }

    @Nested
    class Boost {
        @Test
        void halfStrengthDoublesAmongTwoBrothers() {
            map.boost(Level.CITY, "Lahore", 0.5);
            assertEquals(2.0 / 3, map.score(Level.CITY, "Lahore"), EPS);
            assertEquals(1.0 / 3, map.score(Level.CITY, "Rawalpindi"), EPS);
        }

        @Test
        void strengthPointEightIsTimesFiveAmongThreeBrothers() {
            map.boost(Level.PROVINCE, "Sindh", 0.8);
            assertEquals(5.0 / 7, map.score(Level.PROVINCE, "Sindh"), EPS);
            assertEquals(1.0 / 7, map.score(Level.PROVINCE, "Punjab"), EPS);
            assertEquals(1.0 / 7, map.score(Level.PROVINCE, "Islamabad Capital Territory"), EPS);
        }

        @Test
        void boostingACityAlsoRaisesItsProvince() {
            map.boost(Level.CITY, "Lahore", 0.5);
            assertEquals(2.0 / 4, map.score(Level.PROVINCE, "Punjab"), EPS);
            assertEquals(1.0 / 4, map.score(Level.PROVINCE, "Sindh"), EPS);
        }

        @Test
        void boostingAnAreaRaisesItsCityAndProvince() {
            map.boost(Level.AREA, "Gulberg", 0.9);
            assertEquals(10.0 / 11, map.score(Level.AREA, "Gulberg"), EPS);
            assertEquals(10.0 / 11, map.score(Level.CITY, "Lahore"), EPS);
            assertEquals(10.0 / 12, map.score(Level.PROVINCE, "Punjab"), EPS);
        }

        @Test
        void twoBoostsMultiply() {
            // the worked example from the architecture doc, with three provinces: x10 then x5
            map.boost(Level.CITY, "Lahore", 0.9);
            map.boost(Level.CITY, "Lahore", 0.8);
            assertEquals(50.0 / 52, map.score(Level.PROVINCE, "Punjab"), EPS);
        }

        @Test
        void thousandStrongBoostsStayFinite() {
            for (int i = 0; i < 1000; i++) {
                map.boost(Level.CITY, "Lahore", 0.99);
            }
            allShares(map).forEach((place, share) ->
                    assertTrue(Double.isFinite(share) && share >= 0 && share <= 1, place + " = " + share));
            assertEquals(1.0, map.score(Level.CITY, "Lahore"), EPS);
            assertEquals(1.0, map.score(Level.PROVINCE, "Punjab"), EPS);
            assertEquals(0.0, map.score(Level.CITY, "Rawalpindi"), EPS);
        }
    }

    @Nested
    class Restrict {
        @Test
        void othersAreZeroedAndTheRestRescaled() {
            map.restrict(Level.PROVINCE, List.of("Punjab", "Sindh"));
            assertEquals(0.0, map.score(Level.PROVINCE, "Islamabad Capital Territory"));
            assertEquals(0.5, map.score(Level.PROVINCE, "Punjab"), EPS);
            assertEquals(0.5, map.score(Level.PROVINCE, "Sindh"), EPS);
        }

        @Test
        void childrenOfARuledOutPlaceScoreZero() {
            map.restrict(Level.PROVINCE, List.of("Punjab"));
            assertEquals(0.0, map.score(Level.CITY, "Karachi"));
            assertEquals(0.0, map.score(Level.AREA, "Clifton"));
            assertEquals(0.5, map.score(Level.CITY, "Lahore"), EPS);
        }

        @Test
        void restrictAtCityAlsoRulesOutOtherProvinces() {
            map.restrict(Level.CITY, List.of("Lahore"));
            assertEquals(1.0, map.score(Level.CITY, "Lahore"), EPS);
            assertEquals(0.0, map.score(Level.CITY, "Rawalpindi"));
            assertEquals(1.0, map.score(Level.PROVINCE, "Punjab"), EPS);
            assertEquals(0.0, map.score(Level.PROVINCE, "Sindh"));
            assertEquals(0.0, map.score(Level.PROVINCE, "Islamabad Capital Territory"));
            assertEquals(0.0, map.score(Level.CITY, "Karachi"));
        }

        @Test
        void boostAfterRestrictLeavesRuledOutPlaceAtZero() {
            map.restrict(Level.PROVINCE, List.of("Punjab"));
            map.boost(Level.PROVINCE, "Sindh", 0.9);
            map.boost(Level.CITY, "Karachi", 0.9);
            assertEquals(0.0, map.score(Level.PROVINCE, "Sindh"));
            assertEquals(0.0, map.score(Level.CITY, "Karachi"));
            assertEquals(1.0, map.score(Level.PROVINCE, "Punjab"), EPS);
        }

        @Test
        void everyBrotherRuledOutGivesAllZero() {
            map.restrict(Level.PROVINCE, List.of("Punjab"));
            map.restrict(Level.PROVINCE, List.of("Sindh"));
            for (String p : List.of("Punjab", "Sindh", "Islamabad Capital Territory")) {
                assertEquals(0.0, map.score(Level.PROVINCE, p), p);
            }
            map.childShares(TestPlaceTree.ROOT).values().forEach(s -> assertEquals(0.0, s));
        }

        @Test
        void duplicatesInTheAllowedListAreFine() {
            map.restrict(Level.PROVINCE, List.of("Sindh", "Sindh"));
            assertEquals(1.0, map.score(Level.PROVINCE, "Sindh"), EPS);
        }

        @Test
        void allowedListIsNotModified() {
            List<String> allowed = new ArrayList<>(List.of("Sindh", "Punjab"));
            map.restrict(Level.PROVINCE, allowed);
            assertEquals(List.of("Sindh", "Punjab"), allowed);
        }
    }

    @Nested
    class BadArguments {
        private void assertRejectedAndUnchanged(Class<? extends Throwable> type, Runnable call) {
            Map<String, Double> before = allShares(map);
            assertThrows(type, call::run);
            assertEquals(before, allShares(map));
        }

        @Test
        void routeIsRejected() {
            assertRejectedAndUnchanged(IllegalArgumentException.class, () -> map.boost(Level.ROUTE, "M-2", 0.5));
            assertRejectedAndUnchanged(IllegalArgumentException.class,
                    () -> map.restrict(Level.ROUTE, List.of("M-2")));
        }

        @Test
        void unknownPlaceIsRejected() {
            assertRejectedAndUnchanged(IllegalArgumentException.class, () -> map.boost(Level.CITY, "Atlantis", 0.5));
            assertRejectedAndUnchanged(IllegalArgumentException.class,
                    () -> map.restrict(Level.CITY, List.of("Lahore", "Atlantis")));
        }

        @Test
        void placeAtTheWrongLevelIsRejected() {
            assertRejectedAndUnchanged(IllegalArgumentException.class,
                    () -> map.boost(Level.PROVINCE, "Lahore", 0.5));
            assertRejectedAndUnchanged(IllegalArgumentException.class,
                    () -> map.restrict(Level.CITY, List.of("Punjab")));
        }

        @Test
        void rootCannotBeBoosted() {
            assertRejectedAndUnchanged(IllegalArgumentException.class,
                    () -> map.boost(Level.PROVINCE, TestPlaceTree.ROOT, 0.5));
        }

        @Test
        void strengthAtOrOutsideTheEndsIsRejected() {
            for (double s : new double[] {0.0, 1.0, -0.1, 1.1, Double.NaN}) {
                assertRejectedAndUnchanged(IllegalArgumentException.class, () -> map.boost(Level.CITY, "Lahore", s));
            }
        }

        @Test
        void strengthJustInsideTheEndsIsAllowed() {
            map.boost(Level.CITY, "Lahore", Math.ulp(0.0));
            map.boost(Level.CITY, "Rawalpindi", Math.nextDown(1.0));
            assertTrue(map.score(Level.CITY, "Rawalpindi") > 0.99);
        }

        @Test
        void emptyRestrictIsRejected() {
            assertRejectedAndUnchanged(IllegalArgumentException.class, () -> map.restrict(Level.PROVINCE, List.of()));
        }

        @Test
        void nullsAreRejected() {
            List<String> withNull = new ArrayList<>();
            withNull.add(null);
            assertRejectedAndUnchanged(NullPointerException.class, () -> map.boost(null, "Lahore", 0.5));
            assertRejectedAndUnchanged(NullPointerException.class, () -> map.boost(Level.CITY, null, 0.5));
            assertRejectedAndUnchanged(NullPointerException.class, () -> map.restrict(null, List.of("Sindh")));
            assertRejectedAndUnchanged(NullPointerException.class, () -> map.restrict(Level.PROVINCE, null));
            assertRejectedAndUnchanged(NullPointerException.class, () -> map.restrict(Level.PROVINCE, withNull));
            assertThrows(NullPointerException.class, () -> map.score(null, "Lahore"));
            assertThrows(NullPointerException.class, () -> map.score(Level.CITY, null));
            assertThrows(NullPointerException.class, () -> map.childShares(null));
            assertThrows(NullPointerException.class, () -> new ScoredGuessMap(null));
        }

        @Test
        void repeatedPlaceNamesAreRejectedAndListed() {
            Map<String, List<String>> kids = new LinkedHashMap<>();
            kids.put(TestPlaceTree.ROOT, List.of("Punjab", "Sindh"));
            kids.put("Punjab", List.of("Rawalpindi"));
            kids.put("Sindh", List.of("Karachi"));
            kids.put("Rawalpindi", List.of("Saddar"));
            kids.put("Karachi", List.of("Saddar"));
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> new ScoredGuessMap(new TestPlaceTree(kids)));
            assertTrue(e.getMessage().contains("Saddar"), e.getMessage());
        }

        @Test
        void treeDeeperThanAreaIsRejected() {
            Map<String, List<String>> kids = new LinkedHashMap<>();
            kids.put(TestPlaceTree.ROOT, List.of("Punjab"));
            kids.put("Punjab", List.of("Lahore"));
            kids.put("Lahore", List.of("Gulberg"));
            kids.put("Gulberg", List.of("Main Boulevard"));
            assertThrows(IllegalArgumentException.class, () -> new ScoredGuessMap(new TestPlaceTree(kids)));
        }
    }

    @Nested
    class ScoreLookups {
        @Test
        void unknownPlaceScoresZero() {
            assertEquals(0.0, map.score(Level.CITY, "Atlantis"));
        }

        @Test
        void wrongLevelScoresZero() {
            assertEquals(0.0, map.score(Level.PROVINCE, "Lahore"));
        }

        @Test
        void routeAndRootScoreZero() {
            assertEquals(0.0, map.score(Level.ROUTE, "M-2"));
            assertEquals(0.0, map.score(Level.PROVINCE, TestPlaceTree.ROOT));
        }
    }

    @Nested
    class TopPath {
        @Test
        void picksTheHighestShareAtEachLevel() {
            map.boost(Level.PROVINCE, "Sindh", 0.5);
            map.boost(Level.CITY, "Lahore", 0.9);
            map.boost(Level.AREA, "DHA", 0.5);
            assertEquals(List.of(
                    new ScoredPlace("Punjab", Level.PROVINCE, map.score(Level.PROVINCE, "Punjab")),
                    new ScoredPlace("Lahore", Level.CITY, map.score(Level.CITY, "Lahore")),
                    new ScoredPlace("DHA", Level.AREA, map.score(Level.AREA, "DHA"))), map.topPath());
        }

        @Test
        void tiesGoToTheNameThatSortsFirst() {
            List<ScoredPlace> path = map.topPath();
            assertEquals("Islamabad Capital Territory", path.get(0).place());
            assertEquals("Islamabad", path.get(1).place());
        }

        @Test
        void stopsAtAPlaceWithNoChildren() {
            map.boost(Level.PROVINCE, "Islamabad Capital Territory", 0.9);
            assertEquals(2, map.topPath().size());
        }

        @Test
        void stopsWhenEveryChildIsRuledOut() {
            map.restrict(Level.AREA, List.of("Gulberg"));
            map.restrict(Level.AREA, List.of("DHA")); // Lahore stays possible, but none of its areas
            List<ScoredPlace> path = map.topPath();
            assertEquals(List.of("Punjab", "Lahore"), path.stream().map(ScoredPlace::place).toList());
            assertEquals(1.0, path.get(1).share(), EPS);
        }

        @Test
        void emptyWhenEveryProvinceIsRuledOut() {
            map.restrict(Level.PROVINCE, List.of("Punjab"));
            map.restrict(Level.PROVINCE, List.of("Sindh"));
            assertEquals(List.of(), map.topPath());
        }

        @Test
        void pathCannotBeChanged() {
            List<ScoredPlace> path = map.topPath();
            assertThrows(UnsupportedOperationException.class, path::clear);
        }
    }

    @Nested
    class ChildShares {
        @Test
        void sortedHighestFirstAndSumsToOne() {
            map.boost(Level.PROVINCE, "Sindh", 0.8);
            Map<String, Double> shares = map.childShares(TestPlaceTree.ROOT);
            assertEquals(List.of("Sindh", "Islamabad Capital Territory", "Punjab"), List.copyOf(shares.keySet()));
            assertEquals(5.0 / 7, shares.get("Sindh"), EPS);
            assertEquals(1.0, shares.values().stream().mapToDouble(Double::doubleValue).sum(), EPS);
        }

        @Test
        void ruledOutChildrenAreListedAtZero() {
            map.restrict(Level.CITY, List.of("Rawalpindi"));
            Map<String, Double> shares = map.childShares("Punjab");
            assertEquals(List.of("Rawalpindi", "Lahore"), List.copyOf(shares.keySet()));
            assertEquals(0.0, shares.get("Lahore"));
            assertEquals(1.0, shares.values().stream().mapToDouble(Double::doubleValue).sum(), EPS);
        }

        @Test
        void childrenOfARuledOutPlaceAreAllZero() {
            map.restrict(Level.PROVINCE, List.of("Sindh"));
            map.childShares("Punjab").values().forEach(s -> assertEquals(0.0, s));
        }

        @Test
        void leafHasNoChildren() {
            assertEquals(Map.of(), map.childShares("Clifton"));
        }

        @Test
        void unknownParentIsRejected() {
            assertThrows(IllegalArgumentException.class, () -> map.childShares("Atlantis"));
        }

        @Test
        void resultCannotBeChangedAndDoesNotFollowTheMap() {
            Map<String, Double> shares = map.childShares("Punjab");
            assertThrows(UnsupportedOperationException.class, () -> shares.put("Lahore", 1.0));
            map.boost(Level.CITY, "Lahore", 0.9);
            assertEquals(0.5, shares.get("Lahore"), EPS);
        }
    }

    // ---------- order and concurrency ----------

    /** One update, so the same list can be replayed on several maps. */
    private record Op(boolean isBoost, Level level, List<String> places, double strength) implements Consumer<GuessMap> {
        @Override
        public void accept(GuessMap m) {
            if (isBoost) {
                m.boost(level, places.get(0), strength);
            } else {
                m.restrict(level, places);
            }
        }
    }

    private static List<Op> randomBoosts(Random random, int count) {
        List<String> names = List.copyOf(ALL.keySet());
        List<Op> ops = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String place = names.get(random.nextInt(names.size()));
            ops.add(new Op(true, ALL.get(place), List.of(place), 0.01 + 0.9 * random.nextDouble()));
        }
        return ops;
    }

    @Nested
    class OrderDoesNotMatter {
        @Test
        void sameUpdatesInReverseGiveSameShares() {
            List<Op> ops = new ArrayList<>(randomBoosts(new Random(7), 200));
            ops.add(100, new Op(false, Level.PROVINCE, List.of("Punjab", "Sindh"), 0));
            ops.add(150, new Op(false, Level.AREA, List.of("Gulberg", "Clifton"), 0));
            ScoredGuessMap forward = new ScoredGuessMap(TestPlaceTree.standard());
            ScoredGuessMap backward = new ScoredGuessMap(TestPlaceTree.standard());
            ops.forEach(op -> op.accept(forward));
            List<Op> reversed = new ArrayList<>(ops);
            Collections.reverse(reversed);
            reversed.forEach(op -> op.accept(backward));
            assertSameShares(forward, backward);
        }

        @Test
        void shuffledUpdatesGiveSameShares() {
            List<Op> ops = randomBoosts(new Random(11), 300);
            ScoredGuessMap inOrder = new ScoredGuessMap(TestPlaceTree.standard());
            ScoredGuessMap shuffled = new ScoredGuessMap(TestPlaceTree.standard());
            ops.forEach(op -> op.accept(inOrder));
            List<Op> mixed = new ArrayList<>(ops);
            Collections.shuffle(mixed, new Random(3));
            mixed.forEach(op -> op.accept(shuffled));
            assertSameShares(inOrder, shuffled);
        }
    }

    @Nested
    class ManyThreads {
        @Test
        void eightThreadsGiveTheSameSharesAsOneThread() throws Exception {
            int threads = 8;
            Random random = new Random(42);
            List<List<Op>> perThread = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                perThread.add(new ArrayList<>(randomBoosts(random, 1000)));
            }
            perThread.get(1).add(500, new Op(false, Level.PROVINCE, List.of("Punjab", "Sindh"), 0));
            perThread.get(4).add(200, new Op(false, Level.AREA, List.of("Gulberg", "DHA", "Clifton"), 0));
            perThread.get(6).add(800, new Op(false, Level.CITY, List.of("Lahore", "Karachi", "Rawalpindi"), 0));

            ScoredGuessMap oneThread = new ScoredGuessMap(TestPlaceTree.standard());
            perThread.forEach(ops -> ops.forEach(op -> op.accept(oneThread)));

            ScoredGuessMap shared = new ScoredGuessMap(TestPlaceTree.standard());
            ExecutorService pool = Executors.newFixedThreadPool(threads + 1);
            CountDownLatch start = new CountDownLatch(1);
            AtomicBoolean writing = new AtomicBoolean(true);
            try {
                List<Future<?>> writers = new ArrayList<>();
                for (List<Op> ops : perThread) {
                    writers.add(pool.submit(() -> {
                        start.await();
                        ops.forEach(op -> op.accept(shared));
                        return null;
                    }));
                }
                // a reader running alongside: every read must see a consistent map
                Future<?> reader = pool.submit(() -> {
                    start.await();
                    while (writing.get()) {
                        double sum = shared.childShares(TestPlaceTree.ROOT).values().stream()
                                .mapToDouble(Double::doubleValue).sum();
                        assertTrue(Math.abs(sum - 1.0) < EPS || sum == 0.0, "provinces sum to " + sum);
                        shared.topPath();
                    }
                    return null;
                });
                start.countDown();
                for (Future<?> f : writers) {
                    f.get(60, TimeUnit.SECONDS);
                }
                writing.set(false);
                reader.get(60, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }
            assertSameShares(oneThread, shared);
        }
    }
}
