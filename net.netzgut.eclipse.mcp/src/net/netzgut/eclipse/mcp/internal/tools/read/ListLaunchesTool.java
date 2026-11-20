package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;

/// `list_launches`: running and finished launches with id, origin and state.
@NullMarked
public final class ListLaunchesTool extends BaseTool {

    /// The schema properties [#addState] writes, to splice into an object schema.
    static final String STATE_SCHEMA =
        """
        "processes": {"type": "array", "items": {"type": "object", "properties": {
           "label": {"type": "string"}, "terminated": {"type": "boolean"}, "exitCode": {"type": "integer"}},
           "required": ["label", "terminated"]}},
         "suspended": {"type": "boolean", "description": "A thread is stopped, such as at a breakpoint"},
         "suspendedThread": {"type": "string"},
         "suspendedAt": {"type": "string", "description": "The top stack frame of the suspended thread"}""";

    private static final String NAME  = "list_launches";
    private static final String TITLE = "List Launches";

    private static final String DESCRIPTION =
        "Lists the launches Eclipse knows, oldest first: id (such as L3, for read_console and terminate), "
                                              + "configuration, mode, whether the agent or the user started it, whether it ended, the exit code "
                                              + "of each process, and whether a debug launch is suspended, such as at a breakpoint.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = ListResult.outputSchema("launches",
                                                                            """
                                                                            {"type": "object", "properties": {"id": {"type": "string"}, "configuration": {"type": "string"},
                                                                             "mode": {"type": "string"}, "origin": {"type": "string", "enum": ["agent", "user"]},
                                                                             "terminated": {"type": "boolean", "description": "Every process of the launch ended"},
                                                                             "exitCode": {"type": "integer", "description": "Of the first process"}, %s,
                                                                             "removed": {"type": "boolean",
                                                                                         "description": "Gone from Eclipse's launch list; the console is kept for a while"}},
                                                                             "required": ["id", "mode", "origin", "terminated"]}
                                                                            """
           .formatted(STATE_SCHEMA));

    private final Environment environment;

    public ListLaunchesTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        List<LaunchRegistry.Entry> entries = this.environment.launches().entries();
        Page<LaunchRegistry.Entry> page = Page.of(entries, arguments, Page.DEFAULT_LIMIT);

        long running = entries.stream() //
                              .filter(Predicate.not(entry -> entry.launch().isTerminated())) //
                              .count();

        return ListResult.of(page, "launches") //
                         .summary("%d launches, %d running".formatted(entries.size(), running)) //
                         .line(ListLaunchesTool::line) //
                         .json(ListLaunchesTool::json) //
                         .build();
    }

    static JsonObject json(LaunchRegistry.Entry entry) {
        JsonObject json = new JsonObject();
        json.addProperty("id", entry.id());

        String configuration = entry.configurationName();
        if (configuration != null) {
            json.addProperty("configuration", configuration);
        }

        json.addProperty("mode", entry.launch().getLaunchMode());
        json.addProperty("origin", entry.origin().name().toLowerCase(Locale.ROOT));
        json.addProperty("terminated", entry.launch().isTerminated());

        Integer exitCode = entry.exitCode();
        if (exitCode != null) {
            json.addProperty("exitCode", exitCode);
        }

        if (entry.removed()) {
            json.addProperty("removed", true);
        }

        addState(json, entry);

        return json;
    }

    /// Writes each process with its exit code, and the suspended thread of a debug launch.
    static void addState(JsonObject json, //
                         LaunchRegistry.Entry entry) {
        JsonArray processes = new JsonArray();
        for (LaunchRegistry.ProcessState process : entry.processes()) {
            JsonObject item = new JsonObject();
            item.addProperty("label", process.label());
            item.addProperty("terminated", process.terminated());

            if (process.exitCode() != null) {
                item.addProperty("exitCode", process.exitCode());
            }

            processes.add(item);
        }

        json.add("processes", processes);

        LaunchRegistry.Suspension suspension = entry.suspension();
        if (suspension != null) {
            json.addProperty("suspended", true);
            json.addProperty("suspendedThread", suspension.thread());
            json.addProperty("suspendedAt", suspension.location());
        }
    }

    /// The state for a text line: suspended where, and the exit codes when there are several processes.
    static String stateText(LaunchRegistry.Entry entry) {
        List<String> parts = new ArrayList<>();
        LaunchRegistry.Suspension suspension = entry.suspension();
        if (suspension != null) {
            parts.add("suspended: thread %s at %s; the user resumes it in Eclipse".formatted(suspension.thread(),
                                                                                             suspension.location()));
        }

        List<LaunchRegistry.ProcessState> processes = entry.processes();
        if (processes.size() > 1) {
            for (LaunchRegistry.ProcessState process : processes) {
                String state = process.terminated() ? "ended" : "running";
                if (process.exitCode() != null) {
                    state = "exit code " + process.exitCode();
                }

                parts.add("%s: %s".formatted(process.label(), state));
            }
        }

        return String.join(", ", parts);
    }

    private static String line(LaunchRegistry.Entry entry) {
        String configuration = entry.configurationName();
        if (configuration == null) {
            configuration = "(no configuration)";
        }

        String state = "running";
        if (entry.launch().isTerminated()) {
            state = "terminated";
            Integer exitCode = entry.exitCode();
            if (exitCode != null) {
                state = state + ", exit code " + exitCode;
            }
        }

        if (entry.removed()) {
            state = state + ", removed from Eclipse, console still readable";
        }

        String more = stateText(entry);
        if (more.isEmpty() == false) {
            state = state + ", " + more;
        }

        return "%s %s [%s, started by %s, %s]".formatted(entry.id(),
                                                         configuration,
                                                         entry.launch().getLaunchMode(),
                                                         entry.origin().name().toLowerCase(Locale.ROOT),
                                                         state);
    }
}
