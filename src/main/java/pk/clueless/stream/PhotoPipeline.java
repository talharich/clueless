package pk.clueless.stream;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

import pk.clueless.agents.Agent;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Photo;
import pk.clueless.engine.CandidateChecker;
import pk.clueless.engine.ZoomSearch;
import pk.clueless.geo.GuessMap;
import pk.clueless.verdict.Voter;

/** Runs photos through agents, search and vote. */
public final class PhotoPipeline {

    public static final Duration DEFAULT_AGENT_TIMEOUT = Duration.ofSeconds(20);
    public static final int DEFAULT_WORKERS = 2;
    public static final String THREAD_PREFIX = "clueless-";

    public PhotoPipeline(List<Agent> agents, List<Rule> rules, ZoomSearch search, Voter voter,
                         CandidateChecker checker, Supplier<GuessMap> mapFactory, int workers, Duration agentTimeout) {
    }

    public List<PhotoResult> run(List<Photo> photos) {
        throw new UnsupportedOperationException("not written yet");
    }
}
