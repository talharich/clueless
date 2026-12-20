package pk.clueless.safety;

import pk.clueless.dto.Photo;

/**
 * Decides, before any clue agent runs, whether a photo may be processed at all. Photos of
 * private homes are never located.
 */
public interface PrivacyGate {

    /**
     * Checks one photo. Implementations must be safe to call from several threads at once,
     * and should fail closed: if they cannot decide, they block.
     *
     * @param photo the photo; not null
     * @return whether the photo may be processed, with a reason; never null
     */
    GateResult check(Photo photo);
}
