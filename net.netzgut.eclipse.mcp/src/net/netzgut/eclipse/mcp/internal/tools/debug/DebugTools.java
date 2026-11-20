package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.List;
import java.util.Locale;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.ILaunch;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.HotCodeReplaceReports;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;

/// Lookups shared by the debug tools.
@NullMarked
final class DebugTools {

    static final String USER_LAUNCH_REFUSED =
        "%s was started by the user. The agent may debug it only while 'The agent may debug launches I started' "
                                              + "is on in Preferences > MCP Server.";

    /// The output schema property for [#withHotCodeReplace], with a trailing comma.
    static final String HOT_CODE_REPLACE_PROPERTY =
        """
        "hotCodeReplace": {"type": "array", "description": "What Eclipse's hot code replace did in the launch since the last debug result",
           "items": {"type": "object", "properties": {
              "result": {"type": "string", "enum": ["replaced", "failed", "obsolete"]},
              "message": {"type": "string", "description": "Eclipse's reason for a failure"}},
            "required": ["result"]}},
        """;

    private DebugTools() {
        // Static functions only
    }

    /// A launch the agent may debug, running or ended.
    ///
    /// @throws ToolFailure when the launch is unknown, or the user's and the setting is off
    static LaunchRegistry.Entry visible(String id, //
                                        Debugger debugger) throws ToolFailure {
        LaunchRegistry.Entry entry = debugger.launches().find(id);
        if (entry == null) {
            throw new ToolFailure("There is no launch %s. list_launches lists them.".formatted(id));
        }

        if (debugger.mayDebug(entry) == false) {
            throw new ToolFailure(USER_LAUNCH_REFUSED.formatted(id));
        }

        return entry;
    }

    /// An open stop in a launch the agent may debug.
    ///
    /// @throws ToolFailure when the stop is unknown or ended, naming the thread's new stop if any, or when it belongs to
    ///             a launch the agent may not debug
    static Stops.Stop stop(String id, //
                           Debugger debugger) throws ToolFailure {
        Stops.Stop stop = debugger.stops().find(id);
        if (stop == null) {
            if (debugger.stops().hasEnded(id) == false) {
                throw new ToolFailure("There is no stop %s. get_stack lists the stops of a launch.".formatted(id));
            }

            Stops.Stop successor = debugger.stops().successor(id);
            if (successor == null) {
                throw new ToolFailure("%s has ended: its thread runs again or has ended.".formatted(id));
            }

            throw new ToolFailure("%s has ended. Its thread stopped again as %s.".formatted(id, successor.id()));
        }

        LaunchRegistry.Entry entry = debugger.launches().entry(stop.launch());
        if (entry == null || debugger.mayDebug(entry) == false) {
            throw new ToolFailure(USER_LAUNCH_REFUSED.formatted(entry == null ? "Its launch" : entry.id()));
        }

        return stop;
    }

    /// The stops rendered for a result: the JSON array and one text block per stop.
    static JsonArray stops(List<Stops.Stop> stops, //
                           PathContext paths,
                           Debugger debugger,
                           StringBuilder text) {
        JsonArray array = new JsonArray();
        for (Stops.Stop stop : stops) {
            try {
                StopJson.Rendered rendered = StopJson.render(stop, paths, debugger);
                array.add(StopJson.json(rendered));
                text.append('\n').append(StopJson.text(rendered));
            }
            catch (DebugException _) {
                // The thread resumed or ended while it was read; the stop is gone
            }
        }

        return array;
    }

    /// The result of a tool that reports a launch's stops: the launch, whether it ended with its exit code, and
    /// every stop.
    static ToolResult launchState(LaunchRegistry.Entry entry, //
                                  List<Stops.Stop> stops,
                                  PathContext paths,
                                  Debugger debugger) {
        StringBuilder text = new StringBuilder();
        JsonArray rendered = stops(stops, paths, debugger, text);

        JsonObject json = new JsonObject();
        json.addProperty("launch", entry.id());
        boolean ended = entry.launch().isTerminated();
        json.addProperty("ended", ended);
        Integer exitCode = entry.exitCode();
        if (exitCode != null) {
            json.addProperty("exitCode", exitCode);
        }
        json.add("stops", rendered);

        String head;
        if (rendered.isEmpty() == false) {
            head = "%s has %d stop%s:".formatted(entry.id(), rendered.size(), rendered.size() == 1 ? "" : "s");
        }
        else if (ended) {
            head = "%s has ended%s.".formatted(entry.id(), exitCode == null ? "" : " with exit code " + exitCode);
        }
        else {
            head = "%s runs and has no stop.".formatted(entry.id());
        }

        return ToolResult.of(head + text, json);
    }

    /// The result with the hot code replace reports of the launch added, which clears them.
    static ToolResult withHotCodeReplace(ToolResult result, //
                                         ILaunch launch,
                                         Debugger debugger) {
        List<HotCodeReplaceReports.Report> reports = debugger.hotCodeReplace().take(launch);
        if (reports.isEmpty()) {
            return result;
        }

        JsonObject json = result.structuredContent() instanceof JsonObject object ? object : new JsonObject();

        JsonArray array = new JsonArray();
        StringBuilder text = new StringBuilder(result.text());
        for (HotCodeReplaceReports.Report report : reports) {
            JsonObject item = new JsonObject();
            item.addProperty("result", report.kind().name().toLowerCase(Locale.ROOT));
            String message = report.message();
            if (message != null) {
                item.addProperty("message", message);
            }
            array.add(item);

            text.append('\n').append(switch (report.kind()) {
                case REPLACED -> "Hot code replace: Eclipse replaced the changed classes.";
                case FAILED -> "Hot code replace failed: %s. The old classes keep running, and their frames are marked stale.".formatted(message);
                case OBSOLETE -> "Hot code replace: frames marked obsolete run the old code of a replaced method.";
            });
        }

        JsonObject copy = json.deepCopy();
        copy.add("hotCodeReplace", array);
        return new ToolResult(text.toString(), copy, result.isError());
    }

    /// A running launch the agent may debug.
    ///
    /// @throws ToolFailure when the launch is unknown, ended, or the user's and the setting is off
    static LaunchRegistry.Entry debuggable(String id, //
                                           Debugger debugger) throws ToolFailure {
        LaunchRegistry.Entry entry = debugger.launches().find(id);
        if (entry == null) {
            throw new ToolFailure("There is no launch %s. list_launches lists them.".formatted(id));
        }

        if (entry.launch().isTerminated()) {
            throw new ToolFailure("%s has ended.".formatted(id));
        }

        if (debugger.mayDebug(entry) == false) {
            throw new ToolFailure(USER_LAUNCH_REFUSED.formatted(id));
        }

        return entry;
    }
}
