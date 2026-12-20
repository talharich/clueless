package pk.clueless.agents;

import java.util.List;

import pk.clueless.dto.Clue;
import pk.clueless.dto.EvidenceType;
import pk.clueless.dto.Photo;

/**
 * A clue reader: looks at a photo and reports what it noticed. Each agent covers one evidence
 * type. The pipeline runs agents on their own threads with a timeout, so an agent may be slow
 * or fail without stopping the others.
 */
public interface Agent {

    /**
     * Says which evidence type this agent produces.
     *
     * @return the evidence type; never null, and the same on every call
     */
    EvidenceType type();

    /**
     * Reads clues from a photo. Should stop promptly if its thread is interrupted (the pipeline
     * interrupts agents that run past the timeout).
     *
     * @param photo the photo to read; not null
     * @return the clues found, each with {@code type()} as its evidence type; may be empty,
     *         never null, no null elements
     * @throws Exception if reading fails (for example the model server is down); the pipeline
     *                   records a warning and uses no clues from this agent for this photo
     */
    List<Clue> read(Photo photo) throws Exception;
}
