package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.LogpointLog;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `read_logpoints`: the hits of the agent's logpoints, with the value each one logged.
@NullMarked
public final class ReadLogpointsTool extends BaseTool {

    static final int DEFAULT_ENTRIES = 100;

    private static final String NAME  = "read_logpoints";
    private static final String TITLE = "Read Logpoints";

    private static final String DESCRIPTION =
        "Reads the hits of logpoints, which set_breakpoint sets with log. Each hit has its sequence number, time, "
                                              + "launch, logpoint, thread, and the value of the log expression or why there is none. Without offset it "
                                              + "returns the last hits. With offset it returns the hits from there on; pass the returned nextOffset to "
                                              + "follow a running launch. launch and breakpoint narrow the hits. The last 10000 hits of all logpoints "
                                              + "are kept.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "launch": {"type": "string", "description": "Only the hits in this launch, such as L3"},
           "breakpoint": {"type": "string", "description": "Only the hits of this logpoint, such as B2"},
           "offset": {"type": "integer", "format": "int64", "minimum": 0,
                      "description": "Sequence number to read from, such as a previous nextOffset"},
           "maxEntries": {"type": "integer", "minimum": 1, "maximum": 500,
                          "description": "Most hits to return; default 100"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "entries": {"type": "array", "items": {"type": "object", "properties": {
                                     "sequence": {"type": "integer"}, "time": {"type": "string"},
                                     "launch": {"type": "string"}, "breakpoint": {"type": "string"},
                                     "thread": {"type": "string"},
                                     "text": {"type": "string", "description": "The value of the log expression"},
                                     "error": {"type": "string", "description": "Why the expression has no value"}},
                                   "required": ["sequence", "time", "launch", "breakpoint", "thread"]}},
                                  "nextOffset": {"type": "integer"}, "more": {"type": "boolean"},
                                  "lostBefore": {"type": "boolean", "description": "Hits before offset are no longer kept"}},
                                "required": ["entries", "nextOffset", "more", "lostBefore"]}
                               """)
                  .getAsJsonObject();

    private final Environment environment;

    public ReadLogpointsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, //
                             CallContext context) throws ToolFailure {
        Debugger debugger = this.environment.debugger();
        String launch = arguments.optionalString("launch");
        if (launch != null) {
            DebugTools.visible(launch, debugger);
        }
        String breakpoint = arguments.optionalString("breakpoint");

        Predicate<LogpointLog.Entry> filter = entry -> (launch == null || launch.equals(entry.launch()))
                                                       && (breakpoint == null || breakpoint.equals(entry.breakpoint()))
                                                       && mayRead(entry, debugger);

        LogpointLog.Slice slice = debugger.logpoints() //
                                          .read(arguments.optionalLong("offset"),
                                                arguments.integer("maxEntries", DEFAULT_ENTRIES),
                                                filter);

        JsonArray entries = new JsonArray();
        StringBuilder text = new StringBuilder();
        for (LogpointLog.Entry entry : slice.entries()) {
            entries.add(json(entry));
            text.append(line(entry)).append('\n');
        }

        JsonObject json = new JsonObject();
        json.add("entries", entries);
        json.addProperty("nextOffset", slice.nextSequence());
        json.addProperty("more", slice.more());
        json.addProperty("lostBefore", slice.lostBefore());

        List<String> status = new ArrayList<>();
        status.add(slice.entries().isEmpty() ? "no hits" : "%d hits".formatted(slice.entries().size()));
        if (slice.lostBefore()) {
            status.add("hits before the offset are no longer kept");
        }
        if (slice.more()) {
            status.add("more hits follow");
        }
        status.add("nextOffset " + slice.nextSequence());

        text.append('[').append(String.join(", ", status)).append(']');
        return ToolResult.of(text.toString(), json);
    }

    /// Whether the agent may read a hit now: a hit in a user launch only while the setting allows it.
    private static boolean mayRead(LogpointLog.Entry entry, //
                                   Debugger debugger) {
        LaunchRegistry.Entry launch = debugger.launches().find(entry.launch());
        return launch != null && debugger.mayDebug(launch);
    }

    private static String line(LogpointLog.Entry entry) {
        String value = entry.text() != null ? entry.text() : "(" + entry.error() + ")";
        return "#%d %s %s [%s] %s".formatted(entry.sequence(), entry.launch(), entry.breakpoint(), entry.thread(), value);
    }

    private static JsonObject json(LogpointLog.Entry entry) {
        JsonObject json = new JsonObject();
        json.addProperty("sequence", entry.sequence());
        json.addProperty("time", entry.time().toString());
        json.addProperty("launch", entry.launch());
        json.addProperty("breakpoint", entry.breakpoint());
        json.addProperty("thread", entry.thread());
        if (entry.text() != null) {
            json.addProperty("text", entry.text());
        }
        if (entry.error() != null) {
            json.addProperty("error", entry.error());
        }

        return json;
    }
}
