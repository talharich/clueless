package pk.clueless.engine;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import pk.clueless.dsl.ast.Level;
import pk.clueless.dto.Clue;

/**
 * Wraps a candidate checker and remembers its answers by place and level, so the same lookup is
 * not repeated across photos or threads. Failures (an exception or a null answer) are not
 * remembered, so the next ask tries again.
 *
 * <p>Note: {@link CandidateChecker#check} takes no photo, so a cached answer is only right if the
 * wrapped checker's answer for a place does not depend on which photo is being searched.
 *
 * <p>Thread safety: the only state is a ConcurrentHashMap, filled with computeIfAbsent. For one
 * key, computeIfAbsent runs the real lookup at most once at a time and makes other threads
 * asking for the same key wait for that result, so eight threads asking about Lahore cause one
 * real call. The cached lists are unmodifiable copies. The wrapped checker must not call back
 * into this cache.
 */
public final class CachingCandidateChecker implements CandidateChecker {

    private record Key(String place, Level level) {
    }

    private final CandidateChecker delegate;
    private final ConcurrentHashMap<Key, List<Clue>> cache = new ConcurrentHashMap<>();

    /**
     * Wraps a checker.
     *
     * @param delegate the real checker; not null
     * @throws NullPointerException if delegate is null
     */
    public CachingCandidateChecker(CandidateChecker delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate must not be null");
    }

    /**
     * Returns the cached answer for this place and level, asking the real checker the first time.
     *
     * @param place a place in the tree at exactly {@code level}; not null
     * @param level its level; not null
     * @return the real checker's clues as an unmodifiable list, or null if it returned null
     * @throws NullPointerException if place or level is null, or the answer holds a null clue
     * @throws RuntimeException     whatever the real checker throws; nothing is cached then
     */
    @Override
    public List<Clue> check(String place, Level level) {
        Objects.requireNonNull(place, "place must not be null");
        Objects.requireNonNull(level, "level must not be null");
        return cache.computeIfAbsent(new Key(place, level), k -> {
            List<Clue> answer = delegate.check(place, level);
            return answer == null ? null : List.copyOf(answer); // null means "don't cache"
        });
    }
}
