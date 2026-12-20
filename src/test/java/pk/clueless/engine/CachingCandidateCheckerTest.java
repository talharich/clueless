package pk.clueless.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;
import pk.clueless.dto.ClueKind;
import pk.clueless.dto.EvidenceType;

/** Tests for CachingCandidateChecker. Partitions: repeat asks | different keys | many threads | failures | nulls. */
class CachingCandidateCheckerTest {

    private static final Clue MATCH = new Clue(EvidenceType.MAP, ClueKind.MAP_MATCH, "match", Optional.of("Lahore"),
            Optional.of(Level.CITY), 0.7, OptionalDouble.empty());

    /** Counts real calls; can sleep to widen races, and can fail the first n calls. */
    private static final class Counting implements CandidateChecker {
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger failuresLeft;
        final long sleepMs;

        Counting(int failFirst, long sleepMs) {
            this.failuresLeft = new AtomicInteger(failFirst);
            this.sleepMs = sleepMs;
        }

        @Override
        public List<Clue> check(String place, Level level) {
            calls.incrementAndGet();
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (failuresLeft.getAndDecrement() > 0) {
                throw new IllegalStateException("map service is down");
            }
            return List.of(MATCH);
        }
    }

    @Nested
    class OneThread {
        @Test
        void samePlaceTwiceCallsTheRealCheckerOnce() {
            Counting real = new Counting(0, 0);
            CachingCandidateChecker cache = new CachingCandidateChecker(real);
            assertEquals(List.of(MATCH), cache.check("Lahore", Level.CITY));
            assertEquals(List.of(MATCH), cache.check("Lahore", Level.CITY));
            assertEquals(1, real.calls.get());
        }

        @Test
        void differentPlaceOrLevelIsADifferentKey() {
            Counting real = new Counting(0, 0);
            CachingCandidateChecker cache = new CachingCandidateChecker(real);
            cache.check("Lahore", Level.CITY);
            cache.check("Karachi", Level.CITY);
            cache.check("Lahore", Level.AREA);
            assertEquals(3, real.calls.get());
        }

        @Test
        void failureIsNotCached() {
            Counting real = new Counting(1, 0);
            CachingCandidateChecker cache = new CachingCandidateChecker(real);
            assertThrows(IllegalStateException.class, () -> cache.check("Lahore", Level.CITY));
            assertEquals(List.of(MATCH), cache.check("Lahore", Level.CITY));
            assertEquals(2, real.calls.get());
        }

        @Test
        void nullsAreRejected() {
            assertThrows(NullPointerException.class, () -> new CachingCandidateChecker(null));
            CachingCandidateChecker cache = new CachingCandidateChecker(new Counting(0, 0));
            assertThrows(NullPointerException.class, () -> cache.check(null, Level.CITY));
            assertThrows(NullPointerException.class, () -> cache.check("Lahore", null));
        }
    }

    @Nested
    class ManyThreads {
        @Test
        @Timeout(10)
        void eightThreadsAskingTheSamePlaceMakeOneRealCall() throws Exception {
            Counting real = new Counting(0, 50);
            CachingCandidateChecker cache = new CachingCandidateChecker(real);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                List<Future<List<Clue>>> answers = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    answers.add(pool.submit(() -> {
                        start.await();
                        return cache.check("Lahore", Level.CITY);
                    }));
                }
                start.countDown();
                for (Future<List<Clue>> f : answers) {
                    assertEquals(List.of(MATCH), f.get());
                }
            } finally {
                pool.shutdownNow();
            }
            assertEquals(1, real.calls.get());
        }
    }
}
