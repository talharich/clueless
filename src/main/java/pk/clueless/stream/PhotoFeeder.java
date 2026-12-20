package pk.clueless.stream;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;

import pk.clueless.dto.Photo;

/**
 * Puts photos into the input queue, in order, followed by one {@link #END_OF_STREAM} marker.
 * Meant to run on its own thread.
 *
 * <p>Back-pressure: the queue holds at most {@value #QUEUE_CAPACITY} photos, and
 * {@link BlockingQueue#put} waits while it is full, so the feeder can never get far ahead of the
 * workers and memory stays bounded.
 *
 * <p>If the thread is interrupted while waiting, the feeder stops at once without adding the end
 * marker, and keeps the interrupt flag set.
 *
 * <p>Thread safety: the photo list is an unmodifiable copy and the queue is a thread-safe
 * BlockingQueue, so the feeder can run beside the workers that take from the same queue.
 */
public final class PhotoFeeder implements Runnable {

    /** The input queue's capacity. */
    public static final int QUEUE_CAPACITY = 16;

    /** Put after the last photo. Compared by identity: {@code photo == END_OF_STREAM}. */
    public static final Photo END_OF_STREAM = new Photo("<end of stream>", Path.of(""));

    private final List<Photo> photos;
    private final BlockingQueue<Photo> queue;

    /**
     * Makes a feeder.
     *
     * @param photos the photos to feed, in order; not null, no null elements. Copied.
     * @param queue  an empty-or-not queue whose total capacity is {@value #QUEUE_CAPACITY}; not null
     * @throws NullPointerException     if an argument or photo is null
     * @throws IllegalArgumentException if the queue's capacity is not {@value #QUEUE_CAPACITY}
     */
    public PhotoFeeder(List<Photo> photos, BlockingQueue<Photo> queue) {
        this.photos = List.copyOf(Objects.requireNonNull(photos, "photos must not be null"));
        this.queue = Objects.requireNonNull(queue, "queue must not be null");
        if (queue.size() + queue.remainingCapacity() != QUEUE_CAPACITY) {
            throw new IllegalArgumentException("queue capacity must be " + QUEUE_CAPACITY);
        }
    }

    /**
     * Feeds every photo, then the end marker, waiting whenever the queue is full. Returns early,
     * with the interrupt flag set, if the thread is interrupted.
     */
    @Override
    public void run() {
        try {
            for (Photo p : photos) {
                queue.put(p);
            }
            queue.put(END_OF_STREAM);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
