package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IDebugTarget;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `suspend`: suspends every thread of a debug launch and returns its stops.
@NullMarked
public final class SuspendTool extends BaseTool {

    private static final String NAME  = "suspend";
    private static final String TITLE = "Suspend";

    private static final String DESCRIPTION =
        "Suspends every thread of a debug launch and returns its stops, as get_stack does. It finds where a "
                                              + "launch hangs or loops. A thread suspended this way can be read but cannot call a method, so evaluate "
                                              + "refuses its stop. JVM system threads are left out.";

    private static final String INPUT_SCHEMA = """
                                               {"type": "object", "properties": {
                                                  "launch": {"type": "string", "description": "Launch id, such as L4"}},
                                                "required": ["launch"], "additionalProperties": false}
                                               """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  """
                               + DebugTools.HOT_CODE_REPLACE_PROPERTY
                               + """
                                    "launch": {"type": "string"}, "ended": {"type": "boolean"},
                                    "exitCode": {"type": "integer"},
                                    "stops": {"type": "array", "items": %s}},
                                  "required": ["launch", "ended", "stops"]}
                                 """
           .formatted(StopJson.STOP_SCHEMA)).getAsJsonObject();

    /// How long the threads get to report their suspension.
    private static final Duration SETTLE = Duration.ofSeconds(5);

    private final Environment environment;

    public SuspendTool(Environment environment) {
        super(NAME,
              TITLE, //
              DESCRIPTION,
              Tier.DEBUG,
              INPUT_SCHEMA,
              OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        Debugger debugger = this.environment.debugger();
        LaunchRegistry.Entry entry = DebugTools.debuggable(arguments.string("launch"), debugger);

        IDebugTarget[] targets = entry.launch().getDebugTargets();
        if (targets.length == 0) {
            throw new ToolFailure("%s was not started in debug mode, so it cannot be suspended.".formatted(entry.id()));
        }

        Set<String> before = new HashSet<>();
        debugger.stops().of(entry.launch()).forEach(open -> before.add(open.id()));

        try {
            for (IDebugTarget target : targets) {
                if (target.canSuspend()) {
                    target.suspend();
                }
            }
        }
        catch (DebugException e) {
            throw new ToolFailure("Eclipse could not suspend %s: %s".formatted(entry.id(), e.getStatus().getMessage()));
        }

        debugger.stops().refresh(entry.launch());
        List<Stops.Stop> stops;
        try {
            stops = debugger.stops().awaitAll(entry.launch(), SETTLE, context::isCancelled);
            debugger.hold(stops.stream() //
                               .filter(stop -> before.contains(stop.id()) == false) //
                               .toList());
        }
        catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            return ToolResult.error("Interrupted.");
        }

        return DebugTools.withHotCodeReplace(DebugTools.launchState(entry, stops, this.environment.paths(), debugger),
                                             entry.launch(),
                                             debugger);
    }
}
