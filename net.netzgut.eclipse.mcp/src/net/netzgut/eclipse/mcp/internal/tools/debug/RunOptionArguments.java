package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.NullMarked;

import net.netzgut.eclipse.mcp.internal.eclipse.debug.AgentBreakpoints;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.RunOptions;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;

/// The `breakpoints` and `userBreakpoints` arguments of a tool that starts a debug launch.
@NullMarked
public final class RunOptionArguments {

    /// The input schema properties, to splice into a tool's schema.
    public static final String SCHEMA_PROPERTIES =
        """
        "breakpoints": {"type": "array", "items": {"type": "string"},
                        "description": "Debug mode: the agent breakpoints for this run, such as B1. Default: every agent breakpoint"},
        "userBreakpoints": {"type": "boolean", "description": "Debug mode: the user's breakpoints stop it as well; default false"}""";

    private RunOptionArguments() {
        // Static functions only
    }

    /// The run options in the arguments. Without `breakpoints` every agent breakpoint applies.
    ///
    /// @throws ToolFailure when a named breakpoint is no agent breakpoint
    public static RunOptions parse(Arguments arguments, //
                                   AgentBreakpoints breakpoints) throws ToolFailure {
        boolean userBreakpoints = arguments.bool("userBreakpoints", false);
        if (arguments.has("breakpoints") == false) {
            return new RunOptions(null, userBreakpoints);
        }

        List<String> ids = arguments.strings("breakpoints");
        for (String id : ids) {
            if (breakpoints.find(id) == null) {
                throw new ToolFailure(("There is no agent breakpoint %s. list_breakpoints lists them, and "
                                       + "set_breakpoint sets one.").formatted(id));
            }
        }

        Set<String> listed = new LinkedHashSet<>(ids);
        return new RunOptions(listed, userBreakpoints);
    }
}
