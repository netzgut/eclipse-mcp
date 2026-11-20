package net.netzgut.eclipse.mcp.internal.tools.read;

import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.ConsoleBuffer;
import net.netzgut.eclipse.mcp.internal.eclipse.LaunchRegistry;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;

/// `read_console`: the console output of a launch, as the last lines or from an offset on.
@NullMarked
public final class ReadConsoleTool extends BaseTool {

    static final int DEFAULT_LINES = 200;

    private static final String NAME  = "read_console";
    private static final String TITLE = "Read Console";

    private static final String DESCRIPTION =
        "Reads the console output of a launch, standard output and error interleaved. Without offset it "
                                              + "returns the last lines. With offset it returns the lines from there on; pass the returned "
                                              + "nextOffset to follow a running launch. The last million characters per launch are kept. One read "
                                              + "returns at most 100000 characters; a longer result is cut and says so.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "launch": {"type": "string", "description": "Launch id from list_launches or launch, such as L3"},
           "offset": {"type": "integer", "format": "int64", "minimum": 0,
                      "description": "Character offset to read from, such as a previous nextOffset"},
           "maxLines": {"type": "integer", "minimum": 1, "maximum": 5000,
                        "description": "Most lines to return; default 200"}},
         "required": ["launch"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = JsonParser
                                                              .parseString("""
                                                                           {"type": "object", "properties": {
                                                                              "launch": {"type": "string"}, "text": {"type": "string"},
                                                                              "offset": {"type": "integer"}, "nextOffset": {"type": "integer"},
                                                                              "more": {"type": "boolean"}, "outputLostBefore": {"type": "boolean"},
                                                                              "capped": {"type": "boolean", "description": "The lines were cut at 100000 characters"},
                                                                              "terminated": {"type": "boolean"}, "exitCode": {"type": "integer"}, %s},
                                                                            "required": ["launch", "text", "offset", "nextOffset", "more", "terminated"]}
                                                                           """
           .formatted(ListLaunchesTool.STATE_SCHEMA)).getAsJsonObject();

    private final Environment environment;

    public ReadConsoleTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.READ, INPUT_SCHEMA, OUTPUT_SCHEMA);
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

        Long from = arguments.optionalLong("offset");
        ConsoleBuffer.Slice slice = entry.console().read(from, arguments.integer("maxLines", DEFAULT_LINES));
        Integer exitCode = entry.exitCode();
        boolean terminated = entry.launch().isTerminated();

        JsonObject json = new JsonObject();
        json.addProperty("launch", id);
        json.addProperty("text", slice.text());
        json.addProperty("offset", slice.offset());
        json.addProperty("nextOffset", slice.nextOffset());
        json.addProperty("more", slice.more());
        json.addProperty("outputLostBefore", slice.lostBefore());

        if (slice.capped()) {
            json.addProperty("capped", true);
        }

        json.addProperty("terminated", terminated);

        if (exitCode != null) {
            json.addProperty("exitCode", exitCode);
        }
        ListLaunchesTool.addState(json, entry, this.environment);

        List<String> status = new ArrayList<>();
        if (slice.lostBefore()) {
            status.add("output before offset " + slice.offset() + " is no longer kept");
        }

        if (slice.capped() && from == null) {
            status.add("cut to the last %d characters".formatted(ConsoleBuffer.MAX_RESULT));
        }
        else if (slice.capped()) {
            status.add("cut at %d characters; continue at nextOffset".formatted(ConsoleBuffer.MAX_RESULT));
        }

        if (terminated) {
            String ended = "terminated";
            if (exitCode != null) {
                ended = ended + " with exit code " + exitCode;
            }

            status.add(ended);
        }
        else {
            status.add("running");
        }

        String state = ListLaunchesTool.stateText(entry, this.environment);
        if (state.isEmpty() == false) {
            status.add(state);
        }

        if (slice.more()) {
            status.add("more output follows");
        }

        status.add("nextOffset " + slice.nextOffset());

        String text = slice.text() + "\n[" + id + " " + String.join(", ", status) + "]";
        return ToolResult.of(text, json);
    }
}
