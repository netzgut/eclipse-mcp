package net.netzgut.eclipse.mcp.internal.tools.debug;

import java.time.Duration;
import java.util.List;

import org.eclipse.debug.core.DebugException;
import org.eclipse.debug.core.model.IStackFrame;
import org.eclipse.jdt.debug.core.IJavaStackFrame;
import org.eclipse.jdt.debug.core.IJavaValue;
import org.eclipse.jdt.debug.core.IJavaVariable;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.netzgut.eclipse.mcp.internal.eclipse.debug.Assignments;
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

/// `set_variable`: sets a local, a field or an array element in a frame of a stop to the value of a Java expression.
@NullMarked
public final class SetVariableTool extends BaseTool {

    private static final String NAME  = "set_variable";
    private static final String TITLE = "Set Variable";

    /// The local that the value is assigned to first, so Java's assignment rules apply to it.
    private static final String LOCAL = "__mcp_value";

    private static final String DESCRIPTION =
        "Sets a variable in a stack frame of a stop, such as S7; frame 0 is the top. variable is a path as get_variables "
                                              + "takes it, such as count, this.total or items[2]: a local, a field the frame sees, or an array "
                                              + "element. value is a Java expression evaluated in the frame, such as 42 or List.of(), and runs in "
                                              + "the debugged JVM. Java's assignment rules apply: 5 boxes into an Integer and fits a byte. "
                                              + "Returns the old and the new value. An element of a collection is refused, as get_variables "
                                              + "shows a copy; call a method such as set with evaluate. A final field is refused. In a stop "
                                              + "from suspend the JVM cannot call methods, so only a value that needs no call, such as a "
                                              + "literal into an int, can be set.";

    private static final String INPUT_SCHEMA =
        """
        {"type": "object", "properties": {
           "stop": {"type": "string", "description": "A stop, such as S7"},
           "frame": {"type": "integer", "minimum": 0, "description": "Stack frame index, 0 for the top; default 0"},
           "variable": {"type": "string", "description": "Path of the variable, such as count, this.total or items[2]"},
           "value": {"type": "string", "description": "A Java expression for the new value, such as 42 or List.of()"},
           "timeoutSeconds": {"type": "integer", "minimum": 1, "maximum": 1800,
                              "description": "End the evaluation of value after this long; default %d"}},
         "required": ["stop", "variable", "value"], "additionalProperties": false}
        """.formatted(Evaluations.DEFAULT_TIMEOUT.toSeconds());

    private static final JsonObject OUTPUT_SCHEMA = JsonParser.parseString("""
        {"type": "object", "properties": {
           """ + DebugTools.HOT_CODE_REPLACE_PROPERTY + """
           "stop": {"type": "string"}, "frame": {"type": "integer"}, "variable": {"type": "string"},
           "before": %s,
           "after": %s},
         "required": ["stop", "frame", "variable", "before", "after"]}
        """.formatted(VariableJson.VARIABLE_SCHEMA, VariableJson.VARIABLE_SCHEMA)).getAsJsonObject();

    private final Environment environment;

    public SetVariableTool(Environment environment) {
        super(NAME, TITLE, DESCRIPTION, Tier.DEBUG, INPUT_SCHEMA, OUTPUT_SCHEMA);
        this.environment = environment;
    }

    @Override
    protected ToolResult run(Arguments arguments, CallContext context) throws ToolFailure {
        Stops.Stop stop = DebugTools.stop(arguments.string("stop"), this.environment.debugger());
        int index = arguments.integer("frame", 0);
        String path = arguments.string("variable");
        String expression = arguments.string("value");
        Integer seconds = arguments.optionalInteger("timeoutSeconds");
        Duration timeout = seconds == null ? Evaluations.DEFAULT_TIMEOUT : Duration.ofSeconds(seconds);

        try {
            IJavaStackFrame frame = frame(stop, index);
            IJavaVariable variable;
            try {
                variable = Assignments.variable(frame, path);
            }
            catch (IllegalArgumentException e) {
                throw new ToolFailure(String.valueOf(e.getMessage()));
            }

            Values.Node before = node(path, variable);
            Prepared prepared = value(stop, frame, variable, expression, timeout, context);
            try {
                Assignments.set(variable, prepared.value());
            }
            catch (DebugException e) {
                if (prepared.typeErrors().isEmpty() == false) {
                    throw new ToolFailure("The value does not fit %s:\n%s".formatted(path,
                                                                                    String.join("\n",
                                                                                                prepared.typeErrors())));
                }

                throw new ToolFailure("The JVM did not set %s to %s: %s".formatted(path,
                                                                                  expression,
                                                                                  e.getStatus().getMessage()));
            }
            Values.Node after = node(path, variable);

            JsonObject json = new JsonObject();
            json.addProperty("stop", stop.id());
            json.addProperty("frame", index);
            json.addProperty("variable", path);
            json.add("before", VariableJson.json(before));
            json.add("after", VariableJson.json(after));

            StringBuilder text = new StringBuilder("Set %s in %s frame %d.\n  before:".formatted(path, stop.id(), index));
            VariableJson.text(List.of(before), "    ", text);
            text.append("\n  after:");
            VariableJson.text(List.of(after), "    ", text);

            return DebugTools.withHotCodeReplace(ToolResult.of(text.toString(), json),
                                                 stop.launch(),
                                                 this.environment.debugger());
        }
        catch (DebugException e) {
            throw new ToolFailure("Eclipse could not set %s in %s: %s".formatted(path,
                                                                                stop.id(),
                                                                                e.getStatus().getMessage()));
        }
    }

    private static IJavaStackFrame frame(Stops.Stop stop, //
                                         int index) throws ToolFailure, DebugException {
        IStackFrame[] frames = stop.thread().getStackFrames();
        if (index >= frames.length || frames[index] instanceof IJavaStackFrame == false) {
            throw new ToolFailure("%s has %d frames; frame %d does not exist.".formatted(stop.id(), frames.length, index));
        }

        return (IJavaStackFrame) frames[index];
    }

    /// A value to set, and the compiler's errors when it did not compile as the variable's declared type.
    private record Prepared(IJavaValue value, List<String> typeErrors) {
    }

    /// The value of the expression, or the reason it has none as a refusal.
    ///
    /// The expression is assigned to a local of the variable's declared type first, so Java's assignment rules apply:
    /// `5` boxes into an `Integer` and fits a `byte`, while `300` does not fit a `byte`. When that does not compile,
    /// such as for a type the frame cannot name, the expression is evaluated alone, and its errors are kept for the
    /// refusal in case the JVM refuses the value.
    private Prepared value(Stops.Stop stop, //
                           IJavaStackFrame frame,
                           IJavaVariable variable,
                           String expression,
                           Duration timeout,
                           CallContext context) throws ToolFailure, DebugException {
        Evaluations evaluations = this.environment.debugger().evaluations();
        List<String> typeErrors = List.of();
        String declared = sourceName(variable.getReferenceTypeName());
        if (declared != null) {
            // The cast keeps the declared type: JDT's evaluator gives a byte, short or char local back as an int
            String typed = "%s %s = %s;\n(%s) %s".formatted(declared, LOCAL, expression, declared, LOCAL);
            Evaluations.Assignable assignable = evaluations.assignable(stop, frame, typed, timeout, context::isCancelled);
            switch (assignable) {
                case Evaluations.Assignable.Ready(IJavaValue value) -> {
                    return new Prepared(value, List.of());
                }
                case Evaluations.Assignable.Failed(Evaluations.Outcome.Invalid(List<String> errors)) -> typeErrors =
                    errors;
                case Evaluations.Assignable.Failed(Evaluations.Outcome outcome) -> throw new ToolFailure(failure(stop,
                                                                                                                 expression,
                                                                                                                 timeout,
                                                                                                                 outcome,
                                                                                                                 context));
            }
        }

        return switch (evaluations.assignable(stop, frame, expression, timeout, context::isCancelled)) {
            case Evaluations.Assignable.Ready(IJavaValue value) -> new Prepared(value, typeErrors);
            case Evaluations.Assignable.Failed(Evaluations.Outcome outcome) -> throw new ToolFailure(failure(stop,
                                                                                                             expression,
                                                                                                             timeout,
                                                                                                             outcome,
                                                                                                             context));
        };
    }

    /// The type name as source code names it, such as `app.Outer.Inner` for `app.Outer$Inner`. Absent for a local or
    /// an anonymous class, which source code cannot name.
    private static @Nullable String sourceName(String typeName) {
        String[] segments = typeName.split("\\$", -1);
        for (int i = 1; i < segments.length; i++) {
            if (segments[i].isEmpty() || Character.isDigit(segments[i].charAt(0))) {
                return null;
            }
        }

        return String.join(".", segments);
    }

    private static String failure(Stops.Stop stop, //
                                  String expression,
                                  Duration timeout,
                                  Evaluations.Outcome outcome,
                                  CallContext context) {
        String suspended = stop.reason().kind() == Stops.Kind.SUSPEND
            ? (" %s comes from a suspend, where the JVM cannot call methods. A value that needs no call can be set, "
               + "such as a literal into an int; boxing it into an Integer needs a call.").formatted(stop.id())
            : "";

        return switch (outcome) {
            case Evaluations.Outcome.Invalid(List<String> errors) -> "The value does not compile in this frame:\n"
                                                                     + String.join("\n", errors);
            case Evaluations.Outcome.Threw threw -> (threw.exception() == null ? "The value could not be evaluated: "
                                                                                 + threw.detail()
                : "The value threw %s%s".formatted(threw.exception(),
                                                   threw.message() == null ? "." : ": " + threw.message()))
                                                    + suspended;
            case Evaluations.Outcome.NoValue() -> "%s has no value, so nothing was set.".formatted(expression);
            case Evaluations.Outcome.TimedOut _ when context.isCancelled() -> "The call was cancelled, so nothing was set.";
            case Evaluations.Outcome.TimedOut(boolean ended) -> "The value ran longer than %d seconds, so nothing was set%s"
                .formatted(timeout.toSeconds(),
                           ended ? "." : "; Eclipse could not end it, and the thread may still run it.");
            case Evaluations.Outcome.Value _ -> "The value could not be read.";
        };
    }

    private static Values.Node node(String path, //
                                    IJavaVariable variable) throws DebugException {
        Values.Slot slot = new Values.Slot(path,
                                           variable.getReferenceTypeName(),
                                           JdiValues.value(variable.getValue(), JdiValues.FIELDS_ONLY));
        return Values.render(List.of(slot), 1).getFirst();
    }
}
