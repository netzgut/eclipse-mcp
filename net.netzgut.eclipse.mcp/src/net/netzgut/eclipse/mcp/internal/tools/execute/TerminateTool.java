package net.netzgut.eclipse.mcp.internal.tools.execute;

import org.eclipse.debug.core.DebugException;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.Launches;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Attach;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `terminate`: stops a launch. The agent may stop its own launches, and the user's only while the preference "The
/// agent may stop launches I started" is on. A launch that attached to a JVM is disconnected, so the JVM keeps running.
@NullMarked
public final class TerminateTool extends BaseTool {

    private static final String NAME  = "terminate";
    private static final String TITLE = "Terminate Launch";

    private static final String DESCRIPTION = "Stops a launch by its id from launch or list_launches, and waits up to "
                                              + Launches.TERMINATE_WAIT.toSeconds()
                                              + " seconds for it to end. Launches the user started can only "
                                              + "be stopped when the user allowed it in Preferences > MCP Server. A launch that attached to a JVM is "
                                              + "disconnected instead, and the JVM keeps running.";

    private static final String INPUT_SCHEMA = """
                                               {"type": "object", "properties": {
                                                  "launch": {"type": "string", "description": "Launch id, such as L3"}},
                                                "required": ["launch"], "additionalProperties": false}
                                               """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {"launch": {"type": "string"}, "terminated": {"type": "boolean"},
                                "disconnected": {"type": "boolean", "description": "True when the launch was attached to a JVM, which keeps running"},
                                "exitCode": {"type": "integer"}}, "required": ["launch", "terminated"]}
                               """)
                  .getAsJsonObject();

    private final Environment environment;

    public TerminateTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.LAUNCH, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        String id = arguments.string("launch");
        LaunchRegistry.Entry entry = this.environment.launches().find(id);
        if (entry == null) {
            throw new ToolFailure("Unknown launch " + id + ". list_launches shows the current ids.");
        }
        if (entry.launch().isTerminated()) {
            return result(entry, "%s has already ended".formatted(id));
        }
        if (entry.origin() == LaunchRegistry.Origin.USER
            && this.environment.settings().get().agentMayStopUserLaunches() == false) {
            throw new ToolFailure(("%s was started by the user. The agent may stop it only when the user turns on "
                                   + "\"The agent may stop launches I started\" in Preferences > MCP Server.").formatted(id));
        }

        boolean attached = Attach.isAttached(entry.launch());
        boolean ended;
        try {
            ended = attached ? Attach.disconnect(entry.launch()) : Launches.terminate(entry.launch());
        }
        catch (DebugException e) {
            throw new ToolFailure("Cannot stop %s: %s".formatted(id, e.getStatus().getMessage()));
        }

        if (ended == false) {
            long seconds = (attached ? Attach.DISCONNECT_WAIT : Launches.TERMINATE_WAIT).toSeconds();
            return new ToolResult("%s was asked to stop but is still running after %d seconds.".formatted(id, seconds),
                                  json(entry, attached),
                                  true);
        }

        if (attached) {
            return ToolResult.of("Disconnected %s from its JVM. The JVM resumes and keeps running.".formatted(id),
                                 json(entry, true));
        }

        return result(entry, "Stopped " + id);
    }

    private static ToolResult result(LaunchRegistry.Entry entry, String text) {
        Integer exitCode = entry.exitCode();
        String full = text;
        if (exitCode != null) {
            full = full + " with exit code " + exitCode;
        }
        return ToolResult.of(full + ".", json(entry, false));
    }

    private static JsonObject json(LaunchRegistry.Entry entry, //
                                   boolean disconnected) {
        JsonObject json = new JsonObject();
        json.addProperty("launch", entry.id());
        json.addProperty("terminated", entry.launch().isTerminated());
        if (disconnected) {
            json.addProperty("disconnected", true);
        }
        Integer exitCode = entry.exitCode();
        if (exitCode != null) {
            json.addProperty("exitCode", exitCode);
        }
        return json;
    }
}
