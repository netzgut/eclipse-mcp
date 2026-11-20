package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Which breakpoints apply in a launch the agent started.
///
/// @param breakpoints the ids of the agent breakpoints for this launch, such as `B1`; absent when every agent breakpoint
///            applies
/// @param userBreakpoints whether the user's breakpoints stop the launch
@NullMarked
public record RunOptions(@Nullable Set<String> breakpoints, //
                         boolean userBreakpoints) {

    /// Every agent breakpoint and none of the user's.
    public static final RunOptions DEFAULT = new RunOptions(null, false);

    public RunOptions {
        if (breakpoints != null) {
            breakpoints = Set.copyOf(breakpoints);
        }
    }
}
