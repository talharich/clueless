package pk.clueless.stream;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;

import pk.clueless.dto.Photo;

/** Feeds photos into the input queue. */
public final class PhotoFeeder implements Runnable {

    public static final int QUEUE_CAPACITY = 16;
    public static final Photo END_OF_STREAM = new Photo("<end of stream>", Path.of(""));

    public PhotoFeeder(List<Photo> photos, BlockingQueue<Photo> queue) {
    }

    @Override
    public void run() {
        throw new UnsupportedOperationException("not written yet");
    }
}
