package net.netzgut.eclipse.mcp.internal.eclipse.problems;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// The stored problem baselines of one server, newest last.
///
/// It keeps the newest [#CAPACITY] baselines and drops the oldest first. Nothing survives a restart. Ids are random,
/// so an id from before a restart never matches a new baseline.
@NullMarked
public final class ProblemBaselines {

    /// How many baselines are kept.
    public static final int CAPACITY = 32;

    private static final String ALPHABET  = "abcdefghijkmnpqrstuvwxyz23456789";
    private static final int    ID_LENGTH = 8;

    private final Supplier<String>             ids;
    private final Map<String, ProblemBaseline> baselines = new LinkedHashMap<>();

    /// Baselines with random ids.
    public ProblemBaselines() {
        this(randomIds(new SecureRandom()));
    }

    /// Baselines with ids from `ids`, which must not repeat.
    public ProblemBaselines(Supplier<String> ids) {
        this.ids = ids;
    }

    /// Stores a baseline and returns it, dropping the oldest when [#CAPACITY] are kept already.
    public synchronized ProblemBaseline add(String scope, //
                                            int minimum,
                                            Map<ProblemKey, Integer> counts) {
        String id = this.ids.get();
        while (this.baselines.containsKey(id)) {
            id = this.ids.get();
        }

        ProblemBaseline baseline = new ProblemBaseline(id, scope, minimum, counts);
        this.baselines.put(id, baseline);
        if (this.baselines.size() > CAPACITY) {
            String oldest = this.baselines.keySet().iterator().next();
            this.baselines.remove(oldest);
        }

        return baseline;
    }

    /// The baseline with this id, absent when it was never stored or was dropped.
    public synchronized @Nullable ProblemBaseline find(String id) {
        return this.baselines.get(id);
    }

    private static Supplier<String> randomIds(RandomGenerator random) {
        return () -> {
            StringBuilder id = new StringBuilder(ID_LENGTH);
            for (int i = 0; i < ID_LENGTH; i++) {
                id.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
            }

            return id.toString();
        };
    }
}
