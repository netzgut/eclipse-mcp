package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.time.Duration;
import java.util.List;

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

/// `get_stack`: the stops of a launch, optionally waiting for the first one.
@NullMarked
public final class GetStackTool extends BaseTool {

    private static final String NAME  = "get_stack";
    private static final String TITLE = "Get Stack";

    private static final String DESCRIPTION =
        "Lists where a debug launch is stopped: each stop, such as S7, with its thread, the reason (a breakpoint "
                                              + "such as B1 or the user's, an exception, the end of a step, or a suspend) and the top "
                                              + StopJson.LISTED_FRAMES
                                              + " frames with method, line and file. waitSeconds waits for the first stop when there is none yet, "
                                              + "such as after launch; the wait ends early when the launch ends. A stop ends when its thread runs "
                                              + "again.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "launch": {"type": "string", "description": "Launch id, such as L4"},
           "waitSeconds": {"type": "integer", "minimum": 0, "maximum": 1800,
                           "description": "Wait this long for a first stop; default 0"}},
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

    private final Environment environment;

    public GetStackTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        Debugger debugger = this.environment.debugger();
        LaunchRegistry.Entry entry = DebugTools.visible(arguments.string("launch"), debugger);
        Duration wait = Duration.ofSeconds(arguments.integer("waitSeconds", 0));

        debugger.stops().refresh(entry.launch());
        List<Stops.Stop> stops;
        try {
            stops = debugger.stops().await(entry.launch(), wait, context::isCancelled);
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
