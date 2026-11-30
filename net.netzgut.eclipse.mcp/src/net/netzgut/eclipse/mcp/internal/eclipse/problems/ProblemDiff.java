package net.netzgut.eclipse.mcp.internal.eclipse.problems;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.jspecify.annotations.NullMarked;

/// The difference between a baseline and the current problems.
///
/// Problems are counted, not collected in a set: two equal problems on two equal lines count twice, and fixing one
/// leaves one old problem and one fixed.
///
/// @param added the current problems that are not in the baseline, in their order
/// @param fixed how many problems of the baseline are gone
@NullMarked
public record ProblemDiff<T>(List<T> added, int fixed) {

    public ProblemDiff {
        added = List.copyOf(added);
    }

    /// Compares `current` with `baseline`, identifying each problem by `key`.
    public static <T> ProblemDiff<T> of(Map<ProblemKey, Integer> baseline, //
                                        List<T> current,
                                        Function<T, ProblemKey> key) {
        Map<ProblemKey, Integer> remaining = new HashMap<>(baseline);
        List<T> added = new ArrayList<>();
        for (T problem : current) {
            ProblemKey problemKey = key.apply(problem);
            int left = remaining.getOrDefault(problemKey, 0);
            if (left > 0) {
                remaining.put(problemKey, left - 1);
            }
            else {
                added.add(problem);
            }
        }

        int fixed = remaining.values().stream().mapToInt(Integer::intValue).sum();
        return new ProblemDiff<>(added, fixed);
    }

    /// How often each key occurs in `problems`.
    public static <T> Map<ProblemKey, Integer> counts(List<T> problems, //
                                                     Function<T, ProblemKey> key) {
        Map<ProblemKey, Integer> counts = new HashMap<>();
        for (T problem : problems) {
            counts.merge(key.apply(problem), 1, Integer::sum);
        }

        return counts;
    }
}
