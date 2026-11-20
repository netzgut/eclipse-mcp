package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.jspecify.annotations.NullMarked;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.debug.AgentBreakpoints;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.Json;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `remove_breakpoint`: removes agent breakpoints by id, or all of them.
@NullMarked
public final class RemoveBreakpointTool extends BaseTool {

    private static final String NAME  = "remove_breakpoint";
    private static final String TITLE = "Remove Breakpoint";

    private static final String DESCRIPTION =
        "Removes breakpoints the agent set, by id such as B1, or all of them with all. The user's breakpoints "
                                              + "cannot be removed.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "id": {"type": "string", "description": "An agent breakpoint, such as B1"},
           "all": {"type": "boolean", "description": "Remove every agent breakpoint"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        JsonParser.parseString("""
                               {"type": "object", "properties": {
                                  "removed": {"type": "array", "items": {"type": "string"}}},
                                "required": ["removed"]}
                               """).getAsJsonObject();

    private final Environment environment;

    public RemoveBreakpointTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        String id = arguments.optionalString("id");
        boolean all = arguments.bool("all", false);
        if ((id == null) == (all == false)) {
            throw new ToolFailure("Pass either id or all.");
        }

        AgentBreakpoints breakpoints = this.environment.debugger().breakpoints();
        List<String> ids = id == null ? List.copyOf(breakpoints.all().keySet()) : List.of(id);

        List<String> removed = new ArrayList<>();
        try {
            for (String each : ids) {
                if (breakpoints.remove(each)) {
                    removed.add(each);
                }
                else if (breakpoints.wasDeleted(each)) {
                    throw new ToolFailure("%s was deleted in Eclipse already.".formatted(each));
                }
                else if (id != null) {
                    throw new ToolFailure(("There is no agent breakpoint %s. list_breakpoints lists them; "
                                           + "the user's cannot be removed.").formatted(each));
                }
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Eclipse could not remove the breakpoint: " + e.getStatus().getMessage());
        }

        JsonObject json = new JsonObject();
        json.add("removed", Json.strings(removed));

        String text =
            removed.isEmpty() ? "There were no agent breakpoints." : "Removed " + String.join(", ", removed) + ".";
        return ToolResult.of(text, json);
    }
}
