package pk.clueless.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.function.Supplier;
import java.util.stream.Stream;

import pk.clueless.agents.Agent;
import pk.clueless.agents.LooksLikeAgent;
import pk.clueless.agents.TextAgent;
import pk.clueless.dsl.ParseResult;
import pk.clueless.dsl.RuleError;
import pk.clueless.dsl.RuleFileParser;
import pk.clueless.dsl.ast.Rule;
import pk.clueless.dto.Clue;
import pk.clueless.dto.Photo;
import pk.clueless.engine.Feature;
import pk.clueless.engine.FeatureIndex;
import pk.clueless.engine.NationwideLookup;
import pk.clueless.engine.OsmCandidateChecker;
import pk.clueless.engine.RuleEngine;
import pk.clueless.engine.RulePlaces;
import pk.clueless.engine.TextMatch;
import pk.clueless.engine.ZoomSearch;
import pk.clueless.geo.FilePlaceTree;
import pk.clueless.geo.GuessMap;
import pk.clueless.geo.ScoredGuessMap;
import pk.clueless.ml.ModelServerClient;
import pk.clueless.safety.ModelPrivacyGate;
import pk.clueless.stream.PhotoPipeline;
import pk.clueless.stream.PhotoResult;
import pk.clueless.verdict.Voter;

/**
 * The whole system, wired together: the place tree and map features from data/, every rule file
 * in rules/, the model server's privacy gate and agents, the nationwide map lookup, go-fetch
 * against the map features, the zoom search and the 2-of-3 vote.
 *
 * <p>{@link #start} checks everything it can before any photo is processed, so a missing data
 * file, a rule with a syntax error, or a rule naming a place that is not in the tree stops startup
 * with a message saying what to fix, instead of quietly weakening every answer.
 *
 * <h2>Thread safety</h2>
 * All fields are final and set in {@link #start}. The place tree and feature index are immutable
 * (the index's cache is a ConcurrentHashMap, see its comment), the rules are an unmodifiable list,
 * and the pipeline is safe to call from several threads (see {@link PhotoPipeline}). So one
 * Clueless can serve several web requests at once.
 */
public final class Clueless {

    /** The reviewed list of nationwide brands, in the rules folder: CSV name,why; # lines are comments. */
    public static final String BRANDS_FILE = "national-brands.csv";

    private final FilePlaceTree places;
    private final List<String> rulesLoaded;
    private final Set<String> nationalBrands;
    private final PhotoPipeline pipeline;
    private final FeatureIndex features;

    private Clueless(FilePlaceTree places, List<String> rulesLoaded, Set<String> nationalBrands,
                     PhotoPipeline pipeline, FeatureIndex features) {
        this.places = places;
        this.features = features;
        this.rulesLoaded = List.copyOf(rulesLoaded);
        this.nationalBrands = Set.copyOf(nationalBrands);
        this.pipeline = pipeline;
    }

    /**
     * Loads the data and rules and wires the system. Does not contact the model server: a server
     * that is down shows up per photo (the privacy gate then refuses the photo).
     *
     * @param settings where everything is; not null
     * @return the system, ready to locate photos; never null
     * @throws NullPointerException  if settings is null
     * @throws IllegalStateException if a data file is missing or bad, there are no rule files, a
     *                               rule file has errors, or a rule names a place not in the tree;
     *                               the message lists every problem found
     */
    public static Clueless start(Settings settings) {
        Objects.requireNonNull(settings, "settings must not be null");
        Path placesFile = need(settings.dataDir().resolve("places.json"));
        Path featuresFile = need(settings.dataDir().resolve("features.jsonl"));
        FilePlaceTree places;
        FeatureIndex features;
        try {
            places = FilePlaceTree.load(placesFile);
            features = FeatureIndex.load(featuresFile, places);
        } catch (IllegalArgumentException | UncheckedIOException e) {
            throw new IllegalStateException("bad data file: " + e.getMessage(), e);
        }

        List<Rule> rules = new ArrayList<>();
        List<String> loaded = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (Path file : ruleFiles(settings.rulesDir())) {
            String name = file.getFileName().toString();
            ParseResult parsed;
            try {
                parsed = RuleFileParser.parse(file);
            } catch (IOException e) {
                problems.add(name + ": cannot read: " + e.getMessage());
                continue;
            }
            for (RuleError err : parsed.errors()) {
                problems.add(name + " line " + err.line() + ": " + err.message());
            }
            for (String p : RulePlaces.problems(parsed.rules(), places)) {
                problems.add(name + " " + p);
            }
            rules.addAll(parsed.rules());
            int n = parsed.rules().size();
            loaded.add(name + ": " + n + (n == 1 ? " rule" : " rules"));
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("the rules have problems:\n  " + String.join("\n  ", problems));
        }

        // each call may take as long as all the agents together are allowed to
        Set<String> brands = brands(settings.rulesDir().resolve(BRANDS_FILE));
        ModelServerClient client = new ModelServerClient(settings.modelServer(), settings.agentTimeout());
        List<Agent> agents = List.of(new TextAgent(client),
                new LooksLikeAgent(client, rules, places, settings.lookProvince(), settings.lookMinScore()));
        RuleEngine engine = new RuleEngine();
        Supplier<GuessMap> maps = () -> new ScoredGuessMap(places);
        PhotoPipeline pipeline = new PhotoPipeline(new ModelPrivacyGate(client), agents, rules,
                new ZoomSearch(engine, places, maps), new Voter(engine, places),
                new OsmCandidateChecker(features, settings.clock(), brands),
                new NationwideLookup(features, settings.clock(), brands),
                maps, settings.workers(), settings.agentTimeout());
        return new Clueless(places, loaded, brands.stream().map(TextMatch::key).collect(Collectors.toSet()), pipeline,
                features);
    }

    /** The brand names in the reviewed list, or none if there is no list. */
    private static Set<String> brands(Path file) {
        if (!Files.isRegularFile(file)) {
            return Set.of();
        }
        try {
            Set<String> out = new HashSet<>();
            for (String line : Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
                String name = line.split(",", 2)[0].strip();
                if (!name.isEmpty() && !name.startsWith("#") && !name.equals("name")) {
                    out.add(name);
                }
            }
            return out;
        } catch (IOException e) {
            throw new IllegalStateException("cannot read " + file + ": " + e.getMessage(), e);
        }
    }

    private static Path need(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalStateException(file + " not found: build it with tools/build_data.py "
                    + "(see tools/README.md), or point --data at the folder that has it");
        }
        return file;
    }

    private static List<Path> ruleFiles(Path dir) {
        if (!Files.isDirectory(dir)) {
            throw new IllegalStateException("rules folder " + dir + " not found");
        }
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> found = files.filter(p -> p.getFileName().toString().endsWith(".rules")).sorted().toList();
            if (found.isEmpty()) {
                throw new IllegalStateException("no .rules files in " + dir);
            }
            return found;
        } catch (IOException e) {
            throw new IllegalStateException("cannot list " + dir + ": " + e.getMessage(), e);
        }
    }

    /**
     * Works out where some photos were taken.
     *
     * @param photos the photos; not null, no null elements, ids all different
     * @return one result per photo, sorted by id; never null
     * @throws NullPointerException     if photos or one of them is null
     * @throws IllegalArgumentException if two photos share an id
     * @throws IllegalStateException    if the pipeline itself fails (one bad photo does not)
     */
    public List<PhotoResult> locate(List<Photo> photos) {
        return pipeline.run(photos);
    }

    /**
     * The place tree the system uses.
     *
     * @return the tree; never null, immutable
     */
    public FilePlaceTree places() {
        return places;
    }

    /**
     * Finds the map feature a map match clue is about; see {@link FeatureIndex#matched}.
     *
     * @param clue a clue; not null
     * @return the feature, or empty if the clue is no map match or it is not sure which feature it means
     * @throws NullPointerException if clue is null
     */
    public Optional<Feature> featureOf(Clue clue) {
        return features.matched(clue);
    }

    /**
     * The nationwide brands that map matching ignores, normalised (see {@link TextMatch#key}).
     *
     * @return an unmodifiable set; empty if the rules folder has no {@value #BRANDS_FILE}
     */
    public Set<String> nationalBrands() {
        return nationalBrands;
    }

    /**
     * Which rule files were loaded, e.g. "core.rules: 12 rules", in file name order.
     *
     * @return an unmodifiable list; never null
     */
    public List<String> rulesLoaded() {
        return rulesLoaded;
    }
}
