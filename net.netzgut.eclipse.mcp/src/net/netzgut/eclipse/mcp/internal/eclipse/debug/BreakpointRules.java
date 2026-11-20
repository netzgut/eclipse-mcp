package net.netzgut.eclipse.mcp.internal.eclipse.debug;

import java.util.Set;

import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;

/// Which breakpoints a launch gets, and which launches the agent may debug.
@NullMarked
public final class BreakpointRules {

    private BreakpointRules() {
        // Static functions only
    }

    /// Whether the agent may debug a launch: its own always, the user's only with the setting.
    public static boolean mayDebug(LaunchRegistry.Origin origin, //
                                   boolean userLaunchesAllowed) {
        return origin == LaunchRegistry.Origin.AGENT || userLaunchesAllowed;
    }

    /// Whether a breakpoint may be installed in a launch.
    ///
    /// An agent breakpoint goes only into a launch the agent may debug. One set for named launches goes only into those.
    /// Any other goes into a launch whose list names it or that has no list. A user breakpoint goes into every user
    /// launch, and into an agent launch only when it was started with `userBreakpoints`.
    ///
    /// @param agentId the id of an agent breakpoint, absent for a user breakpoint
    /// @param scope the launches an agent breakpoint was set for, absent when it was set for none
    /// @param launchId the id of the launch, absent for a launch the registry does not know
    /// @param origin who started the launch, absent for a launch the registry does not know
    /// @param options the breakpoint options of the launch
    public static boolean allows(@Nullable String agentId,
                                 @Nullable Set<String> scope,
                                 @Nullable String launchId,
                                 LaunchRegistry.@Nullable Origin origin,
                                 RunOptions options,
                                 boolean userLaunchesAllowed) {
        if (agentId == null) {
            return origin != LaunchRegistry.Origin.AGENT || options.userBreakpoints();
        }

        if (origin == null || mayDebug(origin, userLaunchesAllowed) == false) {
            return false;
        }

        if (scope != null) {
            return launchId != null && scope.contains(launchId);
        }

        Set<String> listed = options.breakpoints();
        return listed == null || listed.contains(agentId);
    }
}
