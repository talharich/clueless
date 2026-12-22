package pk.clueless.stream;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import pk.clueless.agents.Agent;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.Photo;
import pk.clueless.engine.CandidateChecker;
import pk.clueless.engine.FiredRule;
import pk.clueless.engine.NationwideLookup;
import pk.clueless.engine.SearchResult;
import pk.clueless.engine.ZoomSearch;
import pk.clueless.geo.GuessMap;
import pk.clueless.safety.GateResult;
import pk.clueless.safety.PrivacyGate;
import pk.clueless.verdict.Verdict;
import pk.clueless.verdict.VerdictLock;
import pk.clueless.verdict.Voter;

/**
 * Runs a batch of photos through the whole system: a feeder thread puts photos on a bounded
 * queue, worker threads take them off, and for each photo the privacy gate runs first (a blocked
 * photo is REFUSED and goes no further), then the clue agents run in parallel (with a timeout),
 * then the optional {@link NationwideLookup} (which adds map matches for the agents' sign texts,
 * found anywhere in Pakistan, so the zoom has a direction), then the zoom search, then the 2-of-3
 * vote, then the verdict lock. Refuse rules still apply
 * after the gate, as a second line of defence.
 *
 * <h2>Thread safety</h2>
 * Shared between threads during {@link #run}:
 * <ul>
 *   <li><b>The input queue</b> (an ArrayBlockingQueue of {@value PhotoFeeder#QUEUE_CAPACITY}): the
 *       feeder puts and the workers take. Its own lock makes every put and take atomic, and the
 *       end marker is put back by each worker that sees it, so every worker stops.</li>
 *   <li><b>The result collection</b>: a ConcurrentLinkedQueue that workers only add to. It is
 *       read after every worker has finished ({@code Future.get} gives a happens-before edge).</li>
 *   <li><b>The verdict locks</b>: one {@link VerdictLock} per photo, set with compareAndSet.</li>
 *   <li><b>The agent pool</b>: an ExecutorService, which is thread safe. Each photo's agents
 *       return new lists that only that photo's worker reads.</li>
 * </ul>
 * Everything else a worker touches for a photo (clue lists, guess maps, search state) is made
 * by that worker for that photo and never shared. The pipeline's own fields are final, and the
 * agents, rules, search, voter, checker and lookup must be safe to share (the engine pieces are
 * stateless). Every thread and executor started by run() is shut down before it returns, even if
 * something fails.
 */
public final class PhotoPipeline {

    /** How long all agents together get for one photo, unless told otherwise. */
    public static final Duration DEFAULT_AGENT_TIMEOUT = Duration.ofSeconds(20);

    /** How many photos are processed at once, unless told otherwise. */
    public static final int DEFAULT_WORKERS = 2;

    /** Every thread the pipeline starts has a name beginning with this. */
    public static final String THREAD_PREFIX = "clueless-";

    private static final long SHUTDOWN_WAIT_MS = 2_000;

    private final PrivacyGate gate;
    private final List<Agent> agents;
    private final List<Rule> rules;
    private final ZoomSearch search;
    private final Voter voter;
    private final CandidateChecker checker;
    private final Optional<NationwideLookup> lookup;
    private final Supplier<GuessMap> mapFactory;
    private final int workers;
    private final Duration agentTimeout;

    /**
     * Makes a pipeline with {@link #DEFAULT_WORKERS} workers and {@link #DEFAULT_AGENT_TIMEOUT}.
     *
     * @see #PhotoPipeline(PrivacyGate, List, List, ZoomSearch, Voter, CandidateChecker, Supplier, int, Duration)
     */
    public PhotoPipeline(PrivacyGate gate, List<Agent> agents, List<Rule> rules, ZoomSearch search, Voter voter,
                         CandidateChecker checker, Supplier<GuessMap> mapFactory) {
        this(gate, agents, rules, search, voter, checker, mapFactory, DEFAULT_WORKERS, DEFAULT_AGENT_TIMEOUT);
    }

    /**
     * Makes a pipeline with no nationwide lookup: the zoom starts from the agents' clues alone.
     *
     * @see #PhotoPipeline(PrivacyGate, List, List, ZoomSearch, Voter, CandidateChecker, NationwideLookup, Supplier,
     *      int, Duration)
     */
    public PhotoPipeline(PrivacyGate gate, List<Agent> agents, List<Rule> rules, ZoomSearch search, Voter voter,
                         CandidateChecker checker, Supplier<GuessMap> mapFactory, int workers, Duration agentTimeout) {
        this(gate, agents, rules, search, voter, checker, Optional.empty(), mapFactory, workers, agentTimeout);
    }

    /**
     * Makes a pipeline that runs a nationwide lookup between the agents and the zoom search.
     *
     * @param gate         the privacy check, run on every photo before any agent; not null.
     *                     Must be safe to call from several worker threads at once.
     * @param agents       the clue agents, normally one per evidence type; not null, no null
     *                     elements; may be empty. Copied.
     * @param rules        the parsed rules; not null, no null elements. Copied.
     * @param search       the zoom search; not null
     * @param voter        the 2-of-3 voter; not null
     * @param checker      checks candidate places; not null. Shared by every worker, so it must
     *                     be safe to call from several threads at once.
     * @param lookup       searches the whole country for the agents' sign texts before the zoom;
     *                     its clues are added to the agents' clues. Not null; shared by every
     *                     worker (it is thread safe). If it throws, a warning is added and the
     *                     zoom starts from the agents' clues alone.
     * @param mapFactory   makes a fresh guess map on every call, for the voter; not null
     * @param workers      how many photos to process at once, 1 or more
     * @param agentTimeout how long all agents together may take for one photo; positive
     * @throws NullPointerException     if an argument or element is null
     * @throws IllegalArgumentException if workers is below 1 or the timeout is not positive
     */
    public PhotoPipeline(PrivacyGate gate, List<Agent> agents, List<Rule> rules, ZoomSearch search, Voter voter,
                         CandidateChecker checker, NationwideLookup lookup, Supplier<GuessMap> mapFactory, int workers,
                         Duration agentTimeout) {
        this(gate, agents, rules, search, voter, checker,
                Optional.of(Objects.requireNonNull(lookup, "lookup must not be null")), mapFactory, workers,
                agentTimeout);
    }

    private PhotoPipeline(PrivacyGate gate, List<Agent> agents, List<Rule> rules, ZoomSearch search, Voter voter,
                          CandidateChecker checker, Optional<NationwideLookup> lookup, Supplier<GuessMap> mapFactory,
                          int workers, Duration agentTimeout) {
        this.lookup = lookup;
        this.gate = Objects.requireNonNull(gate, "gate must not be null");
        this.agents = List.copyOf(Objects.requireNonNull(agents, "agents must not be null"));
        this.rules = List.copyOf(Objects.requireNonNull(rules, "rules must not be null"));
        this.search = Objects.requireNonNull(search, "search must not be null");
        this.voter = Objects.requireNonNull(voter, "voter must not be null");
        this.checker = Objects.requireNonNull(checker, "checker must not be null");
        this.mapFactory = Objects.requireNonNull(mapFactory, "mapFactory must not be null");
        this.agentTimeout = Objects.requireNonNull(agentTimeout, "agentTimeout must not be null");
        if (workers < 1) {
            throw new IllegalArgumentException("workers must be at least 1, got " + workers);
        }
        if (agentTimeout.isZero() || agentTimeout.isNegative()) {
            throw new IllegalArgumentException("agentTimeout must be positive, got " + agentTimeout);
        }
        this.workers = workers;
    }

    /**
     * Processes a batch of photos.
     *
     * @param photos the photos; not null, no null elements, ids all different. Not modified.
     * @return one result per photo, sorted by photo id, as an unmodifiable list. A photo that is
     *         refused, or whose agents fail or time out, still gets a result.
     * @throws NullPointerException     if photos or one of them is null
     * @throws IllegalArgumentException if two photos share an id
     * @throws IllegalStateException    if a worker fails unexpectedly or this thread is
     *                                  interrupted; every pipeline thread is still stopped
     */
    public List<PhotoResult> run(List<Photo> photos) {
        List<Photo> batch = List.copyOf(Objects.requireNonNull(photos, "photos must not be null"));
        Set<String> ids = new HashSet<>();
        for (Photo p : batch) {
            if (!ids.add(p.id())) {
                throw new IllegalArgumentException("two photos have the id " + p.id());
            }
        }

        BlockingQueue<Photo> queue = new ArrayBlockingQueue<>(PhotoFeeder.QUEUE_CAPACITY);
        Queue<PhotoResult> results = new ConcurrentLinkedQueue<>();
        ExecutorService agentPool = Executors.newFixedThreadPool(workers * Math.max(1, agents.size()),
                named("agent-"));
        ExecutorService workerPool = Executors.newFixedThreadPool(workers, named("worker-"));
        Thread feeder = new Thread(new PhotoFeeder(batch, queue), THREAD_PREFIX + "feeder");
        try {
            feeder.start();
            List<Future<?>> running = new ArrayList<>();
            for (int i = 0; i < workers; i++) {
                running.add(workerPool.submit(() -> work(queue, agentPool, results)));
            }
            for (Future<?> f : running) {
                f.get();
            }
            feeder.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while running the pipeline", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException("a pipeline worker failed", e.getCause());
        } finally {
            feeder.interrupt();
            joinQuietly(feeder);
            stop(workerPool);
            stop(agentPool);
        }
        List<PhotoResult> sorted = new ArrayList<>(results);
        sorted.sort(Comparator.comparing(PhotoResult::photoId));
        return List.copyOf(sorted);
    }

    /** One worker: takes photos until the end marker, which it puts back for the others. */
    private Void work(BlockingQueue<Photo> queue, ExecutorService agentPool, Queue<PhotoResult> results)
            throws InterruptedException {
        while (true) {
            Photo photo = queue.take();
            if (photo == PhotoFeeder.END_OF_STREAM) {
                queue.put(PhotoFeeder.END_OF_STREAM);
                return null;
            }
            results.add(process(photo, agentPool));
        }
    }

    private PhotoResult process(Photo photo, ExecutorService agentPool) throws InterruptedException {
        GateResult privacy = checkPrivacy(photo);
        if (!privacy.allowed()) {
            // no agent, no search, no clues kept: the photo goes no further than this
            Verdict refused = new Verdict(Verdict.Status.REFUSED, List.of(), Map.of(), Set.of(),
                    List.of("refused by the privacy check: " + privacy.reason()));
            return new PhotoResult(photo.id(), refused, List.of(), List.of());
        }
        List<String> warnings = new ArrayList<>();
        try {
            List<Clue> clues = readAll(photo, agentPool, warnings);
            clues.addAll(lookUp(photo, clues, warnings));
            SearchResult found = search.search(rules, clues, checker);
            warnings.addAll(found.warnings());
            warnings.addAll(found.outcome().warnings());
            VerdictLock lock = new VerdictLock();
            lock.tryLock(voter.vote(found, rules, mapFactory));
            Verdict verdict = lock.get().orElseThrow();
            List<String> fired = found.outcome().fired().stream().map(FiredRule::explanation).toList();
            Set<String> ruleTexts = found.outcome().fired().stream().flatMap(f -> f.texts().stream())
                    .collect(Collectors.toSet());
            return new PhotoResult(photo.id(), verdict, warnings, fired, found.allClues(),
                    voter.bestGuess(found, rules, mapFactory), ruleTexts);
        } catch (RuntimeException e) {
            // one bad photo must not stop the batch
            warnings.add("processing failed: " + e);
            Verdict unknown = new Verdict(Verdict.Status.UNKNOWN, List.of(), Map.of(), Set.of(),
                    List.of("no answer: processing failed"));
            return new PhotoResult(photo.id(), unknown, warnings, List.of());
        }
    }

    /** Runs the nationwide lookup, if any; a lookup that fails adds a warning and no clues. */
    private List<Clue> lookUp(Photo photo, List<Clue> clues, List<String> warnings) {
        if (lookup.isEmpty()) {
            return List.of();
        }
        try {
            return lookup.get().lookup(List.copyOf(clues));
        } catch (RuntimeException e) {
            warnings.add("nationwide map lookup failed on " + photo.id() + ": " + e.getMessage());
            return List.of();
        }
    }

    /** Runs the privacy gate; a gate that crashes blocks the photo (fail closed). */
    private GateResult checkPrivacy(Photo photo) {
        try {
            return Objects.requireNonNull(gate.check(photo), "privacy gate returned null");
        } catch (RuntimeException e) {
            return new GateResult(false, "privacy check unavailable");
        }
    }

    /** Runs every agent at once; ones that time out or fail add a warning and no clues. */
    private List<Clue> readAll(Photo photo, ExecutorService agentPool, List<String> warnings)
            throws InterruptedException {
        List<Callable<List<Clue>>> tasks = new ArrayList<>();
        for (Agent agent : agents) {
            tasks.add(() -> agent.read(photo));
        }
        // invokeAll waits for all of them, up to the timeout, and cancels (interrupts) the rest
        List<Future<List<Clue>>> answers = agentPool.invokeAll(tasks, agentTimeout.toMillis(), TimeUnit.MILLISECONDS);
        List<Clue> clues = new ArrayList<>();
        for (int i = 0; i < agents.size(); i++) {
            String name = "agent " + agents.get(i).type();
            try {
                List<Clue> got = answers.get(i).get();
                if (got == null) {
                    warnings.add(name + " returned null for " + photo.id());
                    continue;
                }
                for (Clue c : got) {
                    if (c == null) {
                        warnings.add(name + " returned a null clue for " + photo.id() + "; skipped");
                    } else {
                        clues.add(c);
                    }
                }
            } catch (CancellationException e) {
                warnings.add(name + " timed out after " + agentTimeout.toMillis() + " ms on " + photo.id());
            } catch (ExecutionException e) {
                warnings.add(name + " failed on " + photo.id() + ": " + e.getCause().getMessage());
            }
        }
        return clues;
    }

    private static ThreadFactory named(String kind) {
        AtomicInteger n = new AtomicInteger();
        return r -> new Thread(r, THREAD_PREFIX + kind + n.incrementAndGet());
    }

    /** shutdown, wait, then shutdownNow and wait again. */
    private static void stop(ExecutorService pool) {
        pool.shutdown();
        try {
            if (!pool.awaitTermination(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS)) {
                pool.shutdownNow();
                pool.awaitTermination(SHUTDOWN_WAIT_MS, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static void joinQuietly(Thread t) {
        try {
            t.join(SHUTDOWN_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
