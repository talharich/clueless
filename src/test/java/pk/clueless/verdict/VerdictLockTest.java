package pk.clueless.verdict;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.EvidenceType;
import pk.clueless.geo.ScoredPlace;

/** Tests for VerdictLock and Verdict. Partitions: empty | one lock | second lock | racing threads | bad verdicts. */
class VerdictLockTest {

    private static Verdict unknown(String note) {
        return new Verdict(Verdict.Status.UNKNOWN, List.of(), Map.of(), Set.of(), List.of(note));
    }

    @Nested
    class OneThread {
        @Test
        void emptyLockHasNoVerdict() {
            assertEquals(Optional.empty(), new VerdictLock().get());
        }

        @Test
        void firstLockWinsAndSecondChangesNothing() {
            VerdictLock lock = new VerdictLock();
            Verdict first = unknown("first");
            assertTrue(lock.tryLock(first));
            assertFalse(lock.tryLock(unknown("second")));
            assertEquals(Optional.of(first), lock.get());
        }

        @Test
        void nullVerdictIsRejected() {
            assertThrows(NullPointerException.class, () -> new VerdictLock().tryLock(null));
        }
    }

    @Nested
    class ManyThreads {
        @Test
        @Timeout(10)
        void exactlyOneOfEightRacingThreadsWins() throws Exception {
            for (int round = 0; round < 50; round++) {
                VerdictLock lock = new VerdictLock();
                CountDownLatch start = new CountDownLatch(1);
                ExecutorService pool = Executors.newFixedThreadPool(8);
                try {
                    List<Future<Boolean>> wins = new ArrayList<>();
                    for (int t = 0; t < 8; t++) {
                        Verdict mine = unknown("thread " + t);
                        wins.add(pool.submit(() -> {
                            start.await();
                            return lock.tryLock(mine);
                        }));
                    }
                    start.countDown();
                    int winners = 0;
                    String winner = null;
                    for (int t = 0; t < 8; t++) {
                        if (wins.get(t).get()) {
                            winners++;
                            winner = "thread " + t;
                        }
                    }
                    assertEquals(1, winners);
                    assertEquals(List.of(winner), lock.get().orElseThrow().explanation());
                } finally {
                    pool.shutdownNow();
                }
            }
        }
    }

    @Nested
    class VerdictRecord {
        @Test
        void lockedNeedsAPathAndTwoAgreeingTypes() {
            List<ScoredPlace> path = List.of(new ScoredPlace("Punjab", Level.PROVINCE, 0.9));
            assertThrows(IllegalArgumentException.class, () -> new Verdict(Verdict.Status.LOCKED, List.of(), Map.of(),
                    Set.of(EvidenceType.TEXT, EvidenceType.MAP), List.of()));
            assertThrows(IllegalArgumentException.class, () -> new Verdict(Verdict.Status.LOCKED, path, Map.of(),
                    Set.of(EvidenceType.TEXT), List.of()));
        }

        @Test
        void unknownMustHaveNoPath() {
            List<ScoredPlace> path = List.of(new ScoredPlace("Punjab", Level.PROVINCE, 0.9));
            assertThrows(IllegalArgumentException.class,
                    () -> new Verdict(Verdict.Status.UNKNOWN, path, Map.of(), Set.of(), List.of()));
        }
    }
}
