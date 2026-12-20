package pk.clueless.verdict;

import java.util.Optional;

/** Holds the final verdict for one photo. */
public final class VerdictLock {

    public boolean tryLock(Verdict verdict) {
        throw new UnsupportedOperationException("not written yet");
    }

    public Optional<Verdict> get() {
        throw new UnsupportedOperationException("not written yet");
    }
}
