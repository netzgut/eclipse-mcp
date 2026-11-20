package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.ISourceLocator;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.netzgut.eclipse.mcp.internal.eclipse.PathContext;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.ChangeMarks;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Debugger;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.ElementReader;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.JdiValues;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Stops;
import net.netzgut.eclipse.mcp.internal.eclipse.debug.Values;

/// Renders a stop for the agent: its id, thread, reason and the top frames, as JSON and as text.
@NullMarked
public final class StopJson {

    /// The frames listed per stop. The rest are counted.
    static final int LISTED_FRAMES = 20;

    /// The schema of one stop, to splice into an output schema.
    public static final String STOP_SCHEMA =
        """
        {"type": "object", "properties": {
           "id": {"type": "string"}, "thread": {"type": "string"},
           "reason": {"type": "string", "enum": ["breakpoint", "exception", "step", "suspend"]},
           "breakpoint": {"type": "string", "description": "The agent breakpoint, user for one of the user's, or eclipse for Eclipse's suspend on uncaught exceptions or compilation errors"},
           "exception": {"type": "string"},
           "frames": {"type": "array", "items": {"type": "object", "properties": {
              "index": {"type": "integer"}, "method": {"type": "string"}, "line": {"type": "integer"},
              "path": {"type": "string"}, "obsolete": {"type": "boolean"},
              "stale": {"type": "boolean", "description": "The running class is older than its source, so lines may not match"}},
              "required": ["index", "method", "line"]}},
           "moreFrames": {"type": "integer", "description": "Frames below the listed ones"},
           "variables": {"type": "array", "items": %s,
                         "description": "The top frame's locals, one level deep"},
           "this": {"type": "object", "properties": {"type": {"type": "string"}, "fields": {"type": "integer"}},
                    "description": "The top frame's this; get_variables reads it"}},
         "required": ["id", "thread", "reason", "frames"]}""".formatted(VariableJson.VARIABLE_SCHEMA);

    /// One frame as listed.
    ///
    /// @param path the source file in the client's form, absent without source in the workspace
    /// @param obsolete whether a hot code replace replaced the frame's method
    /// @param stale whether the frame's class is older than its source, after a failed hot code replace
    record Frame(int index, //
                 String method,
                 int line,
                 @Nullable String path,
                 boolean obsolete,
                 boolean stale) {
    }

    /// A stop as listed.
    ///
    /// @param variables the top frame's locals, empty when they could not be read
    /// @param self the top frame's `this`, absent in a static method
    public record Rendered(Stops.Stop stop,
                           String thread,
                           List<Frame> frames,
                           int moreFrames,
                           List<Values.Node> variables,
                           Values.@Nullable Node self) {
    }

    private StopJson() {
        // Static functions only
    }

    /// Reads the thread name, the top frames and the top frame's variables of a stop.
    public static Rendered render(Stops.Stop stop, //
                                  PathContext paths,
                                  Debugger debugger) throws DebugException {
        IStackFrame[] all = stop.thread().getStackFrames();
        int listed = Math.min(all.length, LISTED_FRAMES);
        ISourceLocator locator = stop.launch().getSourceLocator();

        List<Frame> frames = new ArrayList<>();
        for (int i = 0; i < listed; i++) {
            if (all[i] instanceof IJavaStackFrame frame) {
                frames.add(new Frame(i,
                                     method(frame),
                                     frame.getLineNumber(),
                                     path(frame, locator, paths),
                                     frame.isObsolete(),
                                     frame.isOutOfSynch()));
            }
        }

        List<Values.Node> variables = List.of();
        Values.Node self = null;
        if (all.length > 0 && all[0] instanceof IJavaStackFrame top) {
            try (ElementReader elements = debugger.evaluations().elements(stop, top, () -> false)) {
                variables = topVariables(stop, top, debugger.changeMarks(), elements);
                Values.Slot slot = JdiValues.self(top, JdiValues.FIELDS_ONLY);
                if (slot != null) {
                    self = Values.render(List.of(slot), 1).getFirst();
                }
            }
            catch (DebugException _) {
                // The stop is still worth listing without its variables
            }
        }

        return new Rendered(stop, stop.thread().getName(), frames, all.length - listed, variables, self);
    }

    /// The locals of the top frame one level deep, with those that changed marked.
    private static List<Values.Node> topVariables(Stops.Stop stop, //
                                                  IJavaStackFrame top,
                                                  ChangeMarks marks,
                                                  JdiValues.Elements elements) throws DebugException {
        List<Values.Slot> locals = JdiValues.locals(top, elements);
        Set<String> changed = marks.changed(stop, method(top), ChangeMarks.fingerprints(locals));

        List<Values.Node> nodes = new ArrayList<>();
        for (Values.Node node : Values.render(locals, 1)) {
            nodes.add(changed.contains(node.name()) ? node.asChanged() : node);
        }

        return nodes;
    }

    public static JsonObject json(Rendered rendered) {
        Stops.Reason reason = rendered.stop().reason();
        JsonObject json = new JsonObject();
        json.addProperty("id", rendered.stop().id());
        json.addProperty("thread", rendered.thread());
        json.addProperty("reason", reason.kind().name().toLowerCase(Locale.ROOT));
        if (reason.kind() == Stops.Kind.BREAKPOINT || reason.kind() == Stops.Kind.EXCEPTION) {
            json.addProperty("breakpoint", breakpoint(reason));
        }
        if (reason.exception() != null) {
            json.addProperty("exception", reason.exception());
        }

        JsonArray frames = new JsonArray();
        for (Frame frame : rendered.frames()) {
            JsonObject item = new JsonObject();
            item.addProperty("index", frame.index());
            item.addProperty("method", frame.method());
            item.addProperty("line", frame.line());
            if (frame.path() != null) {
                item.addProperty("path", frame.path());
            }
            if (frame.obsolete()) {
                item.addProperty("obsolete", true);
            }
            if (frame.stale()) {
                item.addProperty("stale", true);
            }
            frames.add(item);
        }

        json.add("frames", frames);
        if (rendered.moreFrames() > 0) {
            json.addProperty("moreFrames", rendered.moreFrames());
        }

        json.add("variables", VariableJson.json(rendered.variables()));
        Values.Node self = rendered.self();
        if (self != null) {
            JsonObject item = new JsonObject();
            item.addProperty("type", self.type());
            item.addProperty("fields", Objects.requireNonNullElse(self.size(), 0));
            json.add("this", item);
        }

        return json;
    }

    public static String text(Rendered rendered) {
        Stops.Reason reason = rendered.stop().reason();
        String why = switch (reason.kind()) {
            case BREAKPOINT -> "at breakpoint " + breakpoint(reason);
            case EXCEPTION -> "at %s, breakpoint %s".formatted(reason.exception(), breakpoint(reason));
            case STEP -> "after a step";
            case SUSPEND -> "suspended";
        };

        StringBuilder text =
            new StringBuilder("%s: thread %s, %s".formatted(rendered.stop().id(), rendered.thread(), why));
        for (Frame frame : rendered.frames()) {
            text.append("\n  #%d %s line %d".formatted(frame.index(), frame.method(), frame.line()));
            if (frame.path() != null) {
                text.append(" (").append(frame.path()).append(')');
            }
            if (frame.obsolete()) {
                text.append(" [obsolete]");
            }
            if (frame.stale()) {
                text.append(" [stale: the class is older than its source]");
            }
        }

        if (rendered.moreFrames() > 0) {
            text.append("\n  ... %d more frames".formatted(rendered.moreFrames()));
        }

        if (rendered.variables().isEmpty() == false) {
            text.append("\n  locals:");
            VariableJson.text(rendered.variables(), "    ", text);
        }

        Values.Node self = rendered.self();
        if (self != null) {
            text.append("\n  this: %s with %d fields".formatted(self.type(),
                                                                Objects.requireNonNullElse(self.size(), 0)));
        }

        return text.toString();
    }

    private static String breakpoint(Stops.Reason reason) {
        if (reason.eclipse()) {
            return "eclipse";
        }

        return Objects.requireNonNullElse(reason.breakpoint(), "user");
    }

    /// The method as `com.x.Foo.bar(String, int)`, with a constructor named after its type.
    private static String method(IJavaStackFrame frame) throws DebugException {
        String type = frame.getDeclaringTypeName();
        String name = frame.getMethodName();
        if (frame.isConstructor()) {
            name = type.substring(type.lastIndexOf('.') + 1);
        }

        List<String> parameters = new ArrayList<>();
        for (String parameter : frame.getArgumentTypeNames()) {
            parameters.add(parameter.substring(parameter.lastIndexOf('.') + 1));
        }

        return "%s.%s(%s)".formatted(type, name, String.join(", ", parameters));
    }

    private static @Nullable String path(IJavaStackFrame frame, //
                                         @Nullable ISourceLocator locator,
                                         PathContext paths) {
        if (locator == null) {
            return null;
        }

        if (locator.getSourceElement(frame) instanceof IFile file) {
            return paths.output(file);
        }

        return null;
    }
}
