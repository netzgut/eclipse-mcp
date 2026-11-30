package net.netzgut.eclipse.mcp.internal.eclipse.problems;

import java.util.Map;

import org.jspecify.annotations.NullMarked;

/// The problems of a scope at one moment.
///
/// @param id the id the client passes back, such as `k3x9q2mf`
/// @param scope the workspace path of the scope, `/` for the whole workspace
/// @param minimum the lowest severity it holds, an `IMarker` severity
/// @param counts how often each problem occurred
@NullMarked
public record ProblemBaseline(String id, String scope, int minimum, Map<ProblemKey, Integer> counts) {

    public ProblemBaseline {
        counts = Map.copyOf(counts);
    }
}
