package pk.clueless.verdict;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Holds the final verdict for one photo. Once set, it never changes.
 *
 * <p>Why the verdict is write-once: the only write is {@code compareAndSet(null, verdict)}, which
 * atomically checks that nothing is set yet and sets it in one step. If several threads race,
 * exactly one compareAndSet sees null and succeeds; every later one sees a non-null value and
 * fails without writing. Nothing ever sets it back to null, so after the first success the value
 * is fixed for good. AtomicReference also makes the winning value visible to every thread that
 * calls {@link #get()} afterwards.
 *
 * <p>Thread safety: the only state is the AtomicReference above, so the class is safe to share
 * between threads with no extra locking.
 */
public final class VerdictLock {

    private final AtomicReference<Verdict> verdict = new AtomicReference<>();

    /**
     * Sets the verdict if none has been set yet.
     *
     * @param candidate the verdict to set; not null
     * @return true if this call set it; false if a verdict was already set (it is unchanged)
     * @throws NullPointerException if candidate is null
     */
    public boolean tryLock(Verdict candidate) {
        Objects.requireNonNull(candidate, "verdict must not be null");
        return verdict.compareAndSet(null, candidate);
    }

    /**
     * Reads the verdict.
     *
     * @return the verdict, or empty if none has been set yet
     */
    public Optional<Verdict> get() {
        return Optional.ofNullable(verdict.get());
    }
}
