package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.debug.core.DebugPlugin;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.jdt.debug.core.IJavaBreakpoint;
import org.eclipse.jdt.debug.core.IJavaClassPrepareBreakpoint;
import org.eclipse.jdt.debug.core.IJavaExceptionBreakpoint;
import org.eclipse.jdt.debug.core.IJavaLineBreakpoint;
import org.eclipse.jdt.debug.core.IJavaMethodBreakpoint;
import org.eclipse.jdt.debug.core.IJavaWatchpoint;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.AgentBreakpoints;
import net.netzgut.eclipse.mcp.internal.protocol.CallContext;
import net.netzgut.eclipse.mcp.internal.protocol.ToolFailure;
import net.netzgut.eclipse.mcp.internal.protocol.ToolResult;
import net.netzgut.eclipse.mcp.internal.settings.Tier;
import net.netzgut.eclipse.mcp.internal.tools.Arguments;
import net.netzgut.eclipse.mcp.internal.tools.BaseTool;
import net.netzgut.eclipse.mcp.internal.tools.ListResult;
import net.netzgut.eclipse.mcp.internal.tools.Page;
import net.netzgut.eclipse.mcp.internal.tools.read.Environment;

/// `list_breakpoints`: every Java breakpoint in Eclipse, the agent's and the user's.
@NullMarked
public final class ListBreakpointsTool extends BaseTool {

    private static final String NAME  = "list_breakpoints";
    private static final String TITLE = "List Breakpoints";

    private static final String DESCRIPTION =
        "Lists every Java breakpoint in Eclipse: the agent's with their id, such as B1, and the user's. Each has its "
                                              + "kind, location, condition, hit count, whether it is enabled and who set it. A logpoint has its log "
                                              + "expression, a watchpoint its field and whether it stops on write, read or both. The user's breakpoints stop "
                                              + "an agent launch only when it was started with userBreakpoints. Eclipse's suspend on uncaught exceptions "
                                              + "and on compilation errors is no breakpoint here; its stops name the breakpoint eclipse.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "cursor": {"type": "string", "description": "From a previous call, to get the next page"}},
         "additionalProperties": false}
        """;

    private static final JsonObject OUTPUT_SCHEMA =
        ListResult.outputSchema("breakpoints",
                                """
                                {"type": "object", "properties": {
                                   "id": {"type": "string", "description": "Only for an agent breakpoint"},
                                   "owner": {"type": "string", "enum": ["agent", "user"]},
                                   "kind": {"type": "string", "enum": ["line", "method", "exception", "watchpoint", "classLoad", "other"]},
                                   "path": {"type": "string"}, "line": {"type": "integer"}, "type": {"type": "string"},
                                   "exception": {"type": "string"}, "condition": {"type": "string"}, "hitCount": {"type": "integer"},
                                   "field": {"type": "string", "description": "The field of a watchpoint"},
                                   "modification": {"type": "boolean", "description": "A watchpoint stops where the field is written"},
                                   "access": {"type": "boolean", "description": "A watchpoint stops where the field is read"},
                                   "log": {"type": "string", "description": "The expression of an agent logpoint, which logs instead of stopping"},
                                   "enabled": {"type": "boolean"}},
                                 "required": ["owner", "kind", "enabled"]}
                                """);

    /// One breakpoint as listed.
    private record Row(@Nullable String id,
                       String kind,
                       @Nullable String path,
                       @Nullable Integer line,
                       @Nullable String type,
                       @Nullable String exception,
                       @Nullable String condition,
                       @Nullable Integer hitCount,
                       @Nullable String log,
                       @Nullable Watch watch,
                       boolean enabled) {
    }

    /// What a watchpoint watches.
    private record Watch(String field, //
                         boolean modification,
                         boolean access) {
    }

    private final Environment environment;

    public ListBreakpointsTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        PathContext paths = this.environment.paths();
        List<Row> rows = new ArrayList<>();
        try {
            for (IBreakpoint breakpoint : DebugPlugin.getDefault().getBreakpointManager().getBreakpoints()) {
                if (breakpoint instanceof IJavaBreakpoint java) {
                    rows.add(row(java, paths));
                }
            }
        }
        catch (CoreException e) {
            throw new ToolFailure("Eclipse could not read the breakpoints: " + e.getStatus().getMessage());
        }

        long agent = rows.stream() //
                         .filter(row -> row.id() != null) //
                         .count();

        Page<Row> page = Page.of(rows, arguments, Page.DEFAULT_LIMIT);
        return ListResult.of(page, "breakpoints") //
                         .summary("%d breakpoints, %d of them the agent's".formatted(rows.size(), agent)) //
                         .line(ListBreakpointsTool::line) //
                         .json(ListBreakpointsTool::json) //
                         .build();
    }

    private static Row row(IJavaBreakpoint breakpoint, //
                           PathContext paths) throws CoreException {
        String kind = switch (breakpoint) {
            case IJavaExceptionBreakpoint _ -> "exception";
            case IJavaWatchpoint _ -> "watchpoint";
            case IJavaClassPrepareBreakpoint _ -> "classLoad";
            case IJavaMethodBreakpoint _ -> "method";
            case IJavaLineBreakpoint _ -> "line";
            default -> "other";
        };

        String path = null;
        IMarker marker = breakpoint.getMarker();
        if (marker != null && marker.getResource().getType() == IResource.FILE) {
            path = paths.output(marker.getResource());
        }

        Integer line = null;
        String condition = null;
        if (breakpoint instanceof IJavaLineBreakpoint lineBreakpoint) {
            int number = lineBreakpoint.getLineNumber();
            line = number > 0 ? number : null;
            if (lineBreakpoint.isConditionEnabled()) {
                condition = lineBreakpoint.getCondition();
            }
        }

        String exception = null;
        if (breakpoint instanceof IJavaExceptionBreakpoint exceptionBreakpoint) {
            exception = exceptionBreakpoint.getExceptionTypeName();
        }

        Watch watch = null;
        if (breakpoint instanceof IJavaWatchpoint watchpoint) {
            watch = new Watch(watchpoint.getFieldName(), watchpoint.isModification(), watchpoint.isAccess());
        }

        int hitCount = breakpoint.getHitCount();
        return new Row(AgentBreakpoints.idOf(breakpoint),
                       kind,
                       path,
                       line,
                       exception == null ? breakpoint.getTypeName() : null,
                       exception,
                       condition,
                       hitCount > 0 ? hitCount : null,
                       AgentBreakpoints.logOf(breakpoint),
                       watch,
                       breakpoint.isEnabled());
    }

    private static String line(Row row) {
        StringBuilder text = new StringBuilder();
        text.append(row.id() == null ? "user" : row.id());
        text.append(' ').append(row.kind());
        if (row.path() != null) {
            text.append(' ').append(row.path());
        }
        if (row.line() != null) {
            text.append(':').append(row.line());
        }
        if (row.exception() != null) {
            text.append(' ').append(row.exception());
        }
        Watch watch = row.watch();
        if (watch != null) {
            String on = watch.modification() && watch.access() ? "written or read"
                : watch.modification() ? "written" : "read";
            text.append(" %s.%s where %s".formatted(row.type(), watch.field(), on));
        }
        else if ("classLoad".equals(row.kind())) {
            text.append(' ').append(row.type());
        }
        if (row.condition() != null) {
            text.append(" if ").append(row.condition());
        }
        if (row.hitCount() != null) {
            text.append(" at hit ").append(row.hitCount());
        }
        if (row.log() != null) {
            text.append(" logs ").append(row.log());
        }
        if (row.enabled() == false) {
            text.append(" (disabled)");
        }

        return text.toString();
    }

    private static JsonObject json(Row row) {
        JsonObject json = new JsonObject();
        if (row.id() != null) {
            json.addProperty("id", row.id());
        }

        json.addProperty("owner", row.id() == null ? "user" : "agent");
        json.addProperty("kind", row.kind());
        addIfPresent(json, "path", row.path());
        if (row.line() != null) {
            json.addProperty("line", row.line());
        }
        addIfPresent(json, "type", row.type());
        addIfPresent(json, "exception", row.exception());
        addIfPresent(json, "condition", row.condition());
        if (row.hitCount() != null) {
            json.addProperty("hitCount", row.hitCount());
        }
        addIfPresent(json, "log", row.log());
        Watch watch = row.watch();
        if (watch != null) {
            json.addProperty("field", watch.field());
            json.addProperty("modification", watch.modification());
            json.addProperty("access", watch.access());
        }
        json.addProperty("enabled", row.enabled());

        return json;
    }

    private static void addIfPresent(JsonObject json, //
                                     String key,
                                     @Nullable String value) {
        if (value != null) {
            json.addProperty(key, value);
        }
    }
}
