package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.debug.ElementReader;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Evaluations;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.JdiValues;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Values;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `get_variables`: the variables of a frame, or one value and its children.
@NullMarked
public final class GetVariablesTool extends BaseTool {

    private static final String NAME  = "get_variables";
    private static final String TITLE = "Get Variables";

    private static final String DESCRIPTION =
        "Reads the variables of a stack frame of a stop, such as S7; frame 0 is the top. Without path it returns "
                                              + "this and the local variables. path expands one value, such as this.items[3].name or $1.name for a result of evaluate, and lists its "
                                              + "elements or fields, "
                                              + Values.LISTED_CHILDREN
                                              + " per page. depth expands nested values, up to "
                                              + Values.MAX_DEPTH
                                              + ". Each value has its name, declared and runtime type and value. A collection "
                                              + "shows its elements and a map its entries, read with toArray() in the stop's thread; one that takes longer "
                                              + "than "
                                              + ElementReader.TIMEOUT.toSeconds()
                                              + " seconds, or any in a stop from suspend, shows its fields. "
                                              + "Strings are cut at "
                                              + Values.STRING_LIMIT
                                              + " characters. Without toString, no method but toArray() is called. toString: true adds each object's toString(), cut at "
                                              + Values.STRING_LIMIT
                                              + " characters; it runs code in the debugged JVM, such as a lazy load. A call that throws "
                                              + "or runs longer than "
                                              + Evaluations.TO_STRING_TIMEOUT.toSeconds()
                                              + " seconds is reported instead. A stop "
                                              + "from suspend cannot call toString().";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "stop": {"type": "string", "description": "A stop, such as S7"},
           "frame": {"type": "integer", "minimum": 0, "description": "Stack frame index, 0 for the top; default 0"},
           "path": {"type": "string", "description": "A value to expand, such as this.items[3].name, or $1 for a result of evaluate"},
           "depth": {"type": "integer", "minimum": 1, "maximum": 3, "description": "Levels to expand; default 1"},
           "cursor": {"type": "string", "description": "From a previous call, for the next page of elements"},
           "toString": {"type": "boolean", "description": "Add each object's toString(); default false"}},
         "required": ["stop"], "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA = JsonParser.parseString("""
                                                                           {"type": "object", "properties": {
                                                                              """
                                                                           + DebugTools.HOT_CODE_REPLACE_PROPERTY
                                                                           + """
                                                                                "stop": {"type": "string"}, "frame": {"type": "integer"}, "method": {"type": "string"},
                                                                                "path": {"type": "string"},
                                                                                "value": %s,
                                                                                "variables": {"type": "array", "items": %s},
                                                                                "total": {"type": "integer", "description": "Elements or fields of the value at path"},
                                                                                "nextCursor": {"type": "string", "description": "Pass as cursor for the next page"}},
                                                                              "required": ["stop", "frame", "method", "variables"]}
                                                                             """
           .formatted(VariableJson.VARIABLE_SCHEMA, VariableJson.VARIABLE_SCHEMA)).getAsJsonObject();

    private final Environment environment;

    public GetVariablesTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        Stops.Stop stop = DebugTools.stop(arguments.string("stop"), this.environment.debugger());
        int index = arguments.integer("frame", 0);
        int depth = arguments.integer("depth", 1);
        String path = arguments.optionalString("path");
        boolean describe = arguments.bool("toString", false);
        if (describe && stop.reason().kind() == Stops.Kind.SUSPEND) {
            throw new ToolFailure(("%s comes from a suspend. The JVM calls methods only in a thread stopped by a "
                                   + "breakpoint or a step, so toString() cannot run there. Read it without "
                                   + "toString.").formatted(stop.id()));
        }

        try {
            IStackFrame[] frames = stop.thread().getStackFrames();
            if (index >= frames.length || frames[index] instanceof IJavaStackFrame == false) {
                throw new ToolFailure("%s has %d frames; frame %d does not exist.".formatted(stop.id(),
                                                                                             frames.length,
                                                                                             index));
            }

            IJavaStackFrame frame = (IJavaStackFrame) frames[index];
            try (ElementReader elements =
                this.environment.debugger().evaluations().elements(stop, frame, context::isCancelled)) {
                List<Values.Slot> roots = new ArrayList<>(JdiValues.roots(frame, elements));
                Values.Describer describer = Values.NO_DESCRIPTION;
                if (describe) {
                    describer = this.environment.debugger().evaluations().describer(stop, frame, context::isCancelled);
                }

                JsonObject json = new JsonObject();
                json.addProperty("stop", stop.id());
                json.addProperty("frame", index);
                String method = "%s.%s".formatted(frame.getDeclaringTypeName(), frame.getMethodName());
                json.addProperty("method", method);
                StringBuilder text = new StringBuilder("%s frame %d, %s line %d:".formatted(stop.id(),
                                                                                            index,
                                                                                            method,
                                                                                            frame.getLineNumber()));

                if (path == null) {
                    List<Values.Node> nodes = Values.render(roots, depth, describer);
                    json.add("variables", VariableJson.json(nodes));
                    VariableJson.text(nodes, "  ", text);
                    return DebugTools.withHotCodeReplace(ToolResult.of(text.toString(), json),
                                                         stop.launch(),
                                                         this.environment.debugger());
                }

                roots.addAll(this.environment.debugger().evaluations().results(stop.id(), elements));
                ToolResult expanded = expanded(Values.resolve(roots, path),
                                               path,
                                               depth,
                                               arguments.optionalString("cursor"),
                                               describer,
                                               json,
                                               text);
                return DebugTools.withHotCodeReplace(expanded, stop.launch(), this.environment.debugger());
            }
        }
        catch (IllegalArgumentException e) {
            throw new ToolFailure(String.valueOf(e.getMessage()));
        }
        catch (DebugException e) {
            throw new ToolFailure("Eclipse could not read the variables of %s: %s".formatted(stop.id(),
                                                                                             e.getStatus()
                                                                                              .getMessage()));
        }
    }

    /// The value at a path, and one page of its children.
    private static ToolResult expanded(Values.Slot slot,
                                       String path,
                                       int depth,
                                       @Nullable String cursor,
                                       Values.Describer describer,
                                       JsonObject json,
                                       StringBuilder text) throws ToolFailure, DebugException {
        int offset = 0;
        if (cursor != null) {
            try {
                offset = Integer.parseInt(cursor);
            }
            catch (NumberFormatException _) {
                throw new ToolFailure("The cursor is not one this tool returned.");
            }

            if (offset < 0) {
                throw new ToolFailure("The cursor is not one this tool returned.");
            }
        }

        Values.Node value = Values.render(List.of(slot), 1, describer).getFirst();
        Integer size = value.size();
        int total = size == null ? 0 : size;
        List<Values.Node> children = Values.page(slot.value(), offset, Values.LISTED_CHILDREN, depth, describer);

        json.addProperty("path", path);
        json.add("value", VariableJson.json(value));
        json.add("variables", VariableJson.json(children));
        json.addProperty("total", total);

        VariableJson.text(List.of(value), "  ", text);
        VariableJson.text(children, "    ", text);

        int next = offset + children.size();
        if (children.isEmpty() == false && next < total) {
            json.addProperty("nextCursor", Integer.toString(next));
            text.append("\n  %d of %d shown; pass cursor %d for more.".formatted(next, total, next));
        }

        return ToolResult.of(text.toString(), json);
    }
}
