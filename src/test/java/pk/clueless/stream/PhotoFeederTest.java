package pk.clueless.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import pk.clueless.dto.Photo;

/** Tests for PhotoFeeder. Partitions: no photos | fewer than capacity | more than capacity (blocking) | interrupt. */
class PhotoFeederTest {

    private static List<Photo> photos(int n) {
        return IntStream.range(0, n).mapToObj(i -> new Photo(String.format("p%03d", i), Path.of("p" + i + ".jpg")))
                .toList();
    }

    private static void waitUntilBlocked(Thread t) throws InterruptedException {
        while (t.getState() != Thread.State.WAITING && t.isAlive()) {
            Thread.sleep(5);
        }
    }

    @Nested
    class Ordering {
        @Test
        @Timeout(5)
        void noPhotosGivesOnlyTheEndMarker() throws Exception {
            BlockingQueue<Photo> q = new ArrayBlockingQueue<>(PhotoFeeder.QUEUE_CAPACITY);
            new PhotoFeeder(List.of(), q).run();
            assertSame(PhotoFeeder.END_OF_STREAM, q.take());
            assertTrue(q.isEmpty());
        }

        @Test
        @Timeout(5)
        void photosComeInOrderThenTheEndMarker() throws Exception {
            BlockingQueue<Photo> q = new ArrayBlockingQueue<>(PhotoFeeder.QUEUE_CAPACITY);
            new PhotoFeeder(photos(5), q).run();
            for (Photo p : photos(5)) {
                assertEquals(p, q.take());
            }
            assertSame(PhotoFeeder.END_OF_STREAM, q.take());
        }
    }

    @Nested
    class BackPressure {
        @Test
        @Timeout(10)
        void feederBlocksWhenFullAndResumes() throws Exception {
            BlockingQueue<Photo> q = new ArrayBlockingQueue<>(PhotoFeeder.QUEUE_CAPACITY);
            Thread feeder = new Thread(new PhotoFeeder(photos(40), q), "test-feeder");
            feeder.start();
            waitUntilBlocked(feeder);
            assertTrue(feeder.isAlive());
            assertEquals(16, q.size());

            List<Photo> got = new ArrayList<>();
            Photo p;
            while ((p = q.take()) != PhotoFeeder.END_OF_STREAM) {
                assertTrue(q.size() <= 16);
                got.add(p);
            }
            assertEquals(photos(40), got);
            feeder.join(2000);
            assertFalse(feeder.isAlive());
        }

        @Test
        void queueWithTheWrongCapacityIsRejected() {
            assertThrows(IllegalArgumentException.class,
                    () -> new PhotoFeeder(photos(1), new ArrayBlockingQueue<>(100)));
        }
    }

    @Nested
    class Interrupt {
        @Test
        @Timeout(5)
        void interruptStopsABlockedFeeder() throws Exception {
            BlockingQueue<Photo> q = new ArrayBlockingQueue<>(PhotoFeeder.QUEUE_CAPACITY);
            Thread feeder = new Thread(new PhotoFeeder(photos(40), q), "test-feeder");
            feeder.start();
            waitUntilBlocked(feeder);
            feeder.interrupt();
            feeder.join(2000);
            assertFalse(feeder.isAlive());
            assertEquals(16, q.size()); // nothing more was added, not even the end marker
        }
    }
}
